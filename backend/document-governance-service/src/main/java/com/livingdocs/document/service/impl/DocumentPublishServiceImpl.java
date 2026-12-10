package com.livingdocs.document.service.impl;

import com.livingdocs.document.client.S01PublishAuthorizationClient;
import com.livingdocs.document.dto.response.*;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.model.*;
import com.livingdocs.document.repository.DocumentContentRevisionJpaRepository;
import com.livingdocs.document.repository.DocumentPublishRepository;
import com.livingdocs.document.repository.DocumentPublishRepository.ApprovalProof;
import com.livingdocs.document.security.ManagerEligibilityGuard;
import com.livingdocs.document.repository.DocumentVersionRepository;
import com.livingdocs.document.service.DocumentPublishService;
import com.livingdocs.document.service.SourceReviewGuard;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class DocumentPublishServiceImpl implements DocumentPublishService {
    private final DocumentVersionRepository versions;
    private final DocumentPublishRepository writes;
    private final S01PublishAuthorizationClient authority;
    private final SourceReviewGuard sources;
    private final DocumentContentRevisionJpaRepository contents;
    private final ManagerEligibilityGuard eligibility;
    private final PlatformTransactionManager transactions;
    private final JsonMapper json;

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Outcome publish(UUID versionId, long expectedRevision, String key, Jwt jwt, String correlation) {
        var actor = authority.resolve(jwt, correlation);
        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        var initial = read.execute(tx -> {
            versions.setTenant(actor.tenantId());
            return visible(versionId, actor, false);
        });
        var authorization = authority.requireAllowed(initial, jwt.getTokenValue(), correlation);
        ApprovalProof approved = read.execute(tx -> {
            versions.setTenant(actor.tenantId());
            requireApproved(initial, expectedRevision);
            return requireApproval(initial);
        });
        var source = sources.requireCurrent(initial, correlation);
        return new TransactionTemplate(transactions).execute(tx -> {
            versions.setTenant(actor.tenantId());
            var before = visible(versionId, actor, true);
            requireFreshAuthorization(before, authorization);
            if (!before.equals(initial)) throw new ReviewRevisionConflictException();
            source.requireMatches(before, Instant.now());
            if (!approved.equals(requireApproval(before))) throw invalidApproval();
            return record(before, actor.identityId(), key, correlation, authorization, source, approved);
        });
    }

    private DocumentVersion visible(UUID id, S01AccessContext actor, boolean lock) {
        var version = versions.find(id, actor.tenantId(), lock).orElseThrow(DocumentVersionNotFoundException::new);
        if (actor.grants().stream().noneMatch(g -> g.workspaceId().equals(version.workspaceId())
                && g.permissions().contains("DOCUMENT_READ")
                && (version.repositoryConnectionId() == null || g.repositoryIds().contains(version.repositoryConnectionId())))) {
            throw new DocumentVersionNotFoundException();
        }
        return version;
    }

    private static void requireFreshAuthorization(DocumentVersion version, AuthorizationDecision decision) {
        if (!decision.appliesTo(version, S01PublishAuthorizationClient.ACTION)) {
            throw new ReviewRevisionConflictException();
        }
        if (!decision.evaluatedAt().plusSeconds(30).isAfter(Instant.now())) {
            throw new ApprovalAuthorizationUnavailableException();
        }
    }

    private ApprovalProof requireApproval(DocumentVersion version) {
        var approval = writes.approval(version).orElseThrow(DocumentPublishServiceImpl::invalidApproval);
        var content = contents.findFirstByTenantIdAndVersionIdOrderByRevisionNoDesc(version.tenantId(), version.id())
                .orElseThrow(DocumentPublishServiceImpl::invalidApproval);
        if (!content.getId().toString().equals(approval.contentRevisionId())) throw invalidApproval();
        try {
            eligibility.requireEligible(version, approval.approverId());
        } catch (StaffEditException error) {
            throw invalidApproval();
        }
        return approval;
    }

    private static PublishException invalidApproval() {
        return new PublishException(ReviewErrorCode.STATE_TRANSITION_FORBIDDEN,
                "The current version does not have a valid Final Approval.");
    }

    private void requireApproved(DocumentVersion version, long revision) {
        if (version.revision() != revision) throw new ReviewRevisionConflictException();
        if (version.state() != DocumentState.APPROVED) {
            throw new PublishException(ReviewErrorCode.STATE_TRANSITION_FORBIDDEN, "Only approved versions can be published.");
        }
    }

    private Outcome record(DocumentVersion before, UUID actor, String key, String correlation,
                           AuthorizationDecision authorization, SourceReviewValidation source, ApprovalProof approval) {
        var now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        long revision = writes.transition(before, DocumentState.PUBLISHED, now);
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("previousRevision", before.revision());
        metadata.put("newRevision", revision);
        metadata.put("correlationId", correlation);
        metadata.put("authorization", authorization);
        metadata.put("approvalDecisionId", approval.decisionId());
        metadata.put("contentRevisionId", approval.contentRevisionId());
        metadata.put("sourceValidation", source);
        writes.audit(before, DocumentState.PUBLISHED, actor, "DOCUMENT_PUBLISHED", now, json.writeValueAsString(metadata));
        var binding = new ReviewResponse.SourceBinding(before.repositoryConnectionId(), before.sourceTargetKind(),
                before.sourceTargetRef(), before.sourceSha(), before.sourceComparisonSha(),
                before.sourceConfigRevision(), before.sourceCapturedAt());
        var view = new PublishedDocumentVersionView(before.documentId(), before.id(), DocumentState.PUBLISHED,
                null, revision, binding, now);
        var receipt = writes.save(before, actor, key, before.revision(), 200,
                json.writeValueAsString(SuccessResponse.of(SuccessCode.DOCUMENT_PUBLISHED, view)));
        return new Outcome(receipt.status(), revision, receipt.response());
    }
}
