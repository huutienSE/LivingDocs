package com.livingdocs.document.service.impl;

import com.livingdocs.document.client.S01FreshReviewAuthorizationClient;
import com.livingdocs.document.config.StaffEditsProperties;
import com.livingdocs.document.dto.request.StaffMinorEditRequest;
import com.livingdocs.document.dto.response.ReviewResponse;
import com.livingdocs.document.entity.DocumentContentRevisionEntity;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.mapper.*;
import com.livingdocs.document.model.*;
import com.livingdocs.document.repository.*;
import com.livingdocs.document.security.DocumentReadPolicy;
import com.livingdocs.document.service.StaffMinorEditService;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** No internal HTTP while holding DB locks. Write phase rechecks all captured preconditions. */
@Service @RequiredArgsConstructor
public class StaffMinorEditServiceImpl implements StaffMinorEditService {
    private final DocumentVersionRepository scopes;
    private final DocumentVersionJpaRepository versions;
    private final DocumentContentRevisionJpaRepository contents;
    private final DocumentAuditJpaRepository audits;
    private final StaffMinorEditPolicy policy;
    private final StaffMinorEditMapper mapper;
    private final ReviewContextMapper views;
    private final S01FreshReviewAuthorizationClient fresh;
    private final PlatformTransactionManager transactions;
    private final JsonMapper json;
    private final StaffEditsProperties properties;

    private record Base(DocumentVersion version,DocumentContentRevisionEntity content,ReviewResponse.SourceBinding binding,
                        UUID templateId,String edited) { }

    @Override @Transactional(propagation=Propagation.NOT_SUPPORTED)
    public ReviewResponse edit(UUID id,StaffMinorEditRequest request,long expected,S01AccessContext actor,String token,String correlation){
        var read=new TransactionTemplate(transactions);read.setReadOnly(true);
        var base=read.execute(status->{
            var version=load(id,actor,false); requireVersion(version,expected);
            // Current S01 PR2 cannot evaluate DOCUMENT_* without a repository. Never silently bypass fresh.
            if(version.repositoryConnectionId()==null)throw new ReviewAuthorizationUnavailableException();
            var row=versions.findById(id).orElseThrow(DocumentVersionNotFoundException::new);
            var binding=views.binding(version,row); requireBinding(binding);
            var content=latest(actor.tenantId(),id,request.getBaseContentRevisionNo());
            String edited=policy.apply(content.getContent(),content.getContentFormat(),request.getCorrections());
            return new Base(version,content,binding,row.getTemplateVersionId(),edited);
        });
        var authorization=fresh.requireAllowed(base.version(),token,correlation);
        return new TransactionTemplate(transactions).execute(status->{
            var before=load(id,actor,true); requireVersion(before,expected);
            if(!authorization.appliesTo(before))throw StaffEditException.changed();
            var row=versions.findById(id).orElseThrow(DocumentVersionNotFoundException::new);
            if(!Objects.equals(base.binding(),views.binding(before,row)) || !Objects.equals(base.templateId(),row.getTemplateVersionId()))
                throw StaffEditException.changed();
            var current=latest(actor.tenantId(),id,request.getBaseContentRevisionNo());
            if(!base.content().getId().equals(current.getId()) || !Objects.equals(base.content().getContent(),current.getContent())
                    || base.content().getContentFormat()!=current.getContentFormat() || !Objects.equals(base.content().getContentRef(),current.getContentRef()))
                throw StaffEditException.changed();
            if(current.getRevisionNo()==Integer.MAX_VALUE)throw StaffEditException.scope();
            UUID contentId=UUID.randomUUID();Instant at=Instant.now().truncatedTo(ChronoUnit.MICROS);
            var next=DocumentContentRevisionEntity.attributed(contentId,actor.tenantId(),id,current.getRevisionNo()+1,
                    "urn:livingdocs:s04:content-revision:"+contentId,base.edited(),current.getContentFormat(),at,
                    current.getId(),RevisionAttribution.human(actor.identityId()));
            contents.saveAndFlush(next);
            var after=scopes.contentEdited(before);
            var metadata=new LinkedHashMap<String,Object>();
            metadata.put("reason",request.getReason());metadata.put("baseContentRevisionId",current.getId());
            metadata.put("baseContentRevisionNo",current.getRevisionNo());metadata.put("contentRevisionId",next.getId());
            metadata.put("contentRevisionNo",next.getRevisionNo());metadata.put("correctionCount",request.getCorrections().size());
            metadata.put("previousRevision",before.revision());metadata.put("newRevision",after.revision());
            metadata.put("previousReviewStage",before.reviewStage());metadata.put("newReviewStage",after.reviewStage());
            metadata.put("authorization",authorization);metadata.put("correlationId",correlation);
            audits.saveAndFlush(mapper.audit(before,after,actor.identityId(),at,json.writeValueAsString(metadata)));
            return views.version(after,row);
        });
    }

    private DocumentVersion load(UUID id,S01AccessContext actor,boolean lock){
        var grants=actor.grants().stream().filter(g->g.roles().contains("STAFF") && g.permissions().contains("DOCUMENT_STAFF_REVIEW")).toList();
        if(grants.isEmpty())throw new InsufficientReviewScopeException();
        scopes.setTenant(actor.tenantId());scopes.setQueryTimeout(properties.getQueryTimeoutMs());
        var v=scopes.find(id,actor.tenantId(),lock).orElseThrow(DocumentVersionNotFoundException::new);
        if(!DocumentReadPolicy.permits(grants,v.workspaceId(),v.repositoryConnectionId()))throw new DocumentVersionNotFoundException();
        return v;
    }
    private void requireVersion(DocumentVersion v,long expected){
        if(v.state()!=DocumentState.IN_REVIEW || v.reviewStage()!=ReviewStage.STAFF_REVIEW)throw new InvalidReviewTransitionException();
        if(v.revision()!=expected)throw new ReviewRevisionConflictException();
    }
    private DocumentContentRevisionEntity latest(UUID tenant,UUID id,int baseNo){
        var c=contents.findFirstByTenantIdAndVersionIdOrderByRevisionNoDesc(tenant,id).orElseThrow(StaffEditException::snapshot);
        if(c.getRevisionNo()!=baseNo)throw new ReviewRevisionConflictException();
        if(c.getContent()==null || c.getContentFormat()==null)throw StaffEditException.snapshot();
        return c;
    }
    private void requireBinding(ReviewResponse.SourceBinding b){
        if(b==null || b.getRepositoryConnectionId()==null || !Set.of("PR","TRACKED_BRANCH").contains(Objects.toString(b.getTargetKind(),""))
                || blank(b.getTargetRef()) || blank(b.getConfigRevision()) || b.getCapturedAt()==null || !sha(b.getHeadSha())
                || "PR".equals(b.getTargetKind()) && !sha(b.getComparisonSha()))throw StaffEditException.source();
    }
    private static boolean blank(String s){return s==null || s.isBlank();}
    private static boolean sha(String s){return s!=null && s.matches("(?i)([0-9a-f]{40}|[0-9a-f]{64})");}
}
