package com.livingdocs.document.service.impl;

import com.livingdocs.document.client.S01AccessContextClient;
import com.livingdocs.document.client.S01FreshAuthorizationClient;
import com.livingdocs.document.dto.request.CollectionCreateRequest;
import com.livingdocs.document.dto.response.CollectionPage;
import com.livingdocs.document.dto.response.CollectionView;
import com.livingdocs.document.exception.CollectionNameConflictException;
import com.livingdocs.document.exception.S01AuthorityException;
import com.livingdocs.document.mapper.CollectionMapper;
import com.livingdocs.document.model.S01AccessContext;
import com.livingdocs.document.repository.CollectionJpaRepository;
import com.livingdocs.document.service.CollectionService;
import jakarta.persistence.EntityManager;
import java.net.URI;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CollectionServiceImpl implements CollectionService {
    private static final String CREATE_ACTION = "COLLECTION_CREATE";

    private final S01AccessContextClient contextClient;
    private final S01FreshAuthorizationClient authorizationClient;
    private final URI contextEndpoint;
    private final TransactionTemplate reads;
    private final TransactionTemplate writes;
    private final EntityManager entityManager;
    private final CollectionJpaRepository collections;
    private final CollectionMapper mapper;

    public CollectionServiceImpl(S01AccessContextClient contextClient, S01FreshAuthorizationClient authorizationClient,
            @Value("${livingdocs.authorization.access-context-uri:${livingdocs.submit.access-context-uri:${livingdocs.review.access-context-uri:}}}")
            String accessContextUri,
            @Value("${livingdocs.authorization.access-context-allow-insecure-http:${livingdocs.submit.allow-insecure-http:${livingdocs.review.allow-insecure-http:false}}}")
            boolean allowInsecureHttp,
            PlatformTransactionManager transactionManager, EntityManager entityManager,
            CollectionJpaRepository collections, CollectionMapper mapper) {
        this.contextClient = contextClient;
        this.authorizationClient = authorizationClient;
        this.contextEndpoint = S01AccessContextClient.endpoint(accessContextUri, allowInsecureHttp);
        this.reads = new TransactionTemplate(transactionManager);
        this.reads.setReadOnly(true);
        this.writes = new TransactionTemplate(transactionManager);
        this.entityManager = entityManager;
        this.collections = collections;
        this.mapper = mapper;
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public CollectionPage list(UUID workspaceId, int page, int size, Jwt actor, String correlationId) {
        S01AccessContext access = requireMembership(workspaceId, actor, correlationId);
        return reads.execute(status -> {
            activateTenant(access.tenantId());
            var result = collections.findActiveInWorkspace(access.tenantId(), workspaceId, PageRequest.of(page, size));
            return new CollectionPage(result.getContent().stream().map(mapper::toView).toList(),
                    page, size, result.getTotalElements());
        });
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public CollectionView create(UUID workspaceId, CollectionCreateRequest request, Jwt actor, String correlationId) {
        S01AccessContext access = requireMembership(workspaceId, actor, correlationId);
        var decision = authorizationClient.requireAllowed(access.tenantId(), workspaceId, null,
                actor.getTokenValue(), correlationId, CREATE_ACTION);
        UUID collectionId = UUID.randomUUID();
        return writes.execute(status -> {
            activateTenant(access.tenantId());
            int written = collections.insertActiveWithAudit(collectionId, access.tenantId(), workspaceId,
                    request.getName(), access.identityId(), correlationId, decision.decisionId(), decision.authzRevision());
            if (written == 0) throw new CollectionNameConflictException();
            return new CollectionView(collectionId, workspaceId, request.getName(), "ACTIVE");
        });
    }

    private S01AccessContext requireMembership(UUID workspaceId, Jwt actor, String correlationId) {
        S01AccessContext access = contextClient.resolve(actor, contextEndpoint, correlationId);
        if (!access.activeWorkspaceIds().contains(workspaceId)) throw S01AuthorityException.forbidden();
        return access;
    }

    private void activateTenant(UUID tenantId) {
        entityManager.createNativeQuery("SELECT set_config('app.tenant_id', :tenantId, true)")
                .setParameter("tenantId", tenantId.toString())
                .getSingleResult();
    }
}
