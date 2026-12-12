package com.livingdocs.document.service.impl;

import com.livingdocs.document.client.S01AccessContextClient;
import com.livingdocs.document.client.S01FreshAuthorizationClient;
import com.livingdocs.document.dto.request.TemplateCloneRequest;
import com.livingdocs.document.dto.response.TemplateCloneResponse;
import com.livingdocs.document.entity.DocumentTemplateEntity;
import com.livingdocs.document.entity.DocumentTemplateVersionEntity;
import com.livingdocs.document.exception.DocumentReadException;
import com.livingdocs.document.exception.S01AuthorityException;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.model.S01AccessContext;
import com.livingdocs.document.repository.TemplateJpaRepository;
import com.livingdocs.document.repository.DocumentTemplateVersionJpaRepository;
import com.livingdocs.document.service.TemplateCloneService;
import jakarta.persistence.EntityManager;
import java.net.URI;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class TemplateCloneServiceImpl implements TemplateCloneService {
    private static final String CLONE_ACTION = "TEMPLATE_CLONE";

    private final S01AccessContextClient contextClient;
    private final S01FreshAuthorizationClient authorizationClient;
    private final URI contextEndpoint;
    private final TransactionTemplate reads;
    private final TransactionTemplate writes;
    private final EntityManager entityManager;
    private final TemplateJpaRepository templates;
    private final DocumentTemplateVersionJpaRepository versions;

    public TemplateCloneServiceImpl(
            S01AccessContextClient contextClient,
            S01FreshAuthorizationClient authorizationClient,
            @Value("${livingdocs.authorization.access-context-uri:${livingdocs.submit.access-context-uri:${livingdocs.review.access-context-uri:}}}")
            String accessContextUri,
            @Value("${livingdocs.authorization.access-context-allow-insecure-http:${livingdocs.submit.allow-insecure-http:${livingdocs.review.allow-insecure-http:false}}}")
            boolean allowInsecureHttp,
            PlatformTransactionManager transactionManager,
            EntityManager entityManager,
            TemplateJpaRepository templates,
            DocumentTemplateVersionJpaRepository versions) {
        this.contextClient = contextClient;
        this.authorizationClient = authorizationClient;
        this.contextEndpoint = S01AccessContextClient.endpoint(accessContextUri, allowInsecureHttp);
        this.reads = new TransactionTemplate(transactionManager);
        this.reads.setReadOnly(true);
        this.writes = new TransactionTemplate(transactionManager);
        this.entityManager = entityManager;
        this.templates = templates;
        this.versions = versions;
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public TemplateCloneResponse clone(
            UUID templateId, TemplateCloneRequest request, Jwt actor, String correlationId) {
        S01AccessContext access = contextClient.resolve(actor, contextEndpoint, correlationId);
        DocumentTemplateEntity source = reads.execute(status -> {
            activateTenant(access.tenantId());
            return templates.findByTenantIdAndId(access.tenantId(), templateId)
                    .filter(t -> "WORKSPACE".equals(t.getScopeType())
                            && access.activeWorkspaceIds().contains(t.getScopeRef()))
                    .orElseThrow(TemplateCloneServiceImpl::notFound);
        });

        UUID workspaceId = source.getScopeRef();
        if (!access.activeWorkspaceIds().contains(workspaceId)) {
            throw S01AuthorityException.forbidden();
        }

        var decision = authorizationClient.requireAllowed(
                access.tenantId(), workspaceId, null,
                actor.getTokenValue(), correlationId, CLONE_ACTION);

        DocumentTemplateVersionEntity sourceVersion = reads.execute(status -> {
            activateTenant(access.tenantId());
            return versions.findByTenantIdAndTemplateId(
                    access.tenantId(), templateId,
                    PageRequest.of(0, 1, Sort.by(Sort.Direction.DESC, "versionNo")))
                    .stream().findFirst()
                    .orElseThrow(TemplateCloneServiceImpl::notFound);
        });

        UUID newTemplateId = UUID.randomUUID();
        UUID newVersionId = UUID.randomUUID();

        int written = writes.execute(status -> {
            activateTenant(access.tenantId());
            return templates.cloneWithAudit(
                    access.tenantId(), workspaceId, templateId,
                    newTemplateId, newVersionId, request.getName(),
                    access.identityId().toString(), decision.decisionId(),
                    decision.authzRevision(), correlationId, sourceVersion.getVersionNo());
        });

        if (written != 1) {
            throw notFound();
        }

        return new TemplateCloneResponse(
                newTemplateId, workspaceId, request.getName(), "DRAFT", 1);
    }

    private void activateTenant(UUID tenantId) {
        entityManager.createNativeQuery(
                "SELECT set_config('app.tenant_id', :tenantId, true)")
                .setParameter("tenantId", tenantId.toString())
                .getSingleResult();
    }

    private static DocumentReadException notFound() {
        return new DocumentReadException(
                ReviewErrorCode.DOCUMENT_NOT_FOUND, "Template not found.");
    }
}
