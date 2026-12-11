package com.livingdocs.document.client;

import com.livingdocs.document.exception.DocumentCreationException;
import com.livingdocs.document.exception.S01AuthorityException;
import com.livingdocs.document.model.AuthorizationDecision;
import com.livingdocs.document.model.S01AccessContext;
import java.net.URI;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** S01 API-038 context and fresh API-039 DOCUMENT_AUTHOR adapter for API-100. */
@Component
public class S01DocumentCreationAuthorizationClient {
    private static final String DOCUMENT_AUTHOR_ACTION = "DOCUMENT_AUTHOR";

    private final S01AccessContextClient accessContextClient;
    private final S01FreshAuthorizationClient freshAuthorizationClient;
    private final URI accessContextEndpoint;

    public S01DocumentCreationAuthorizationClient(
            S01AccessContextClient accessContextClient,
            S01FreshAuthorizationClient freshAuthorizationClient,
            @Value("${livingdocs.authorization.access-context-uri:${livingdocs.submit.access-context-uri:${livingdocs.review.access-context-uri:}}}")
                    String accessContextUri,
            @Value("${livingdocs.authorization.access-context-allow-insecure-http:${livingdocs.submit.allow-insecure-http:${livingdocs.review.allow-insecure-http:false}}}")
                    boolean allowInsecureHttp) {
        this.accessContextClient = accessContextClient;
        this.freshAuthorizationClient = freshAuthorizationClient;
        this.accessContextEndpoint = S01AccessContextClient.endpoint(accessContextUri, allowInsecureHttp);
    }

    @Transactional(propagation = Propagation.NEVER)
    public S01AccessContext resolveAccessContext(Jwt jwt, String correlationId) {
        if (jwt == null) {
            throw DocumentCreationException.unauthenticated();
        }
        if (accessContextEndpoint == null) {
            throw DocumentCreationException.authorizationUnavailable();
        }
        try {
            return accessContextClient.resolve(jwt, accessContextEndpoint, correlationId);
        } catch (S01AuthorityException ex) {
            throw mapAuthorityException(ex);
        }
    }

    @Transactional(propagation = Propagation.NEVER)
    public AuthorizationDecision requireDocumentAuthor(
            UUID tenantId,
            UUID workspaceId,
            UUID repositoryConnectionId,
            String userAccessToken,
            String correlationId) {
        try {
            AuthorizationDecision decision = freshAuthorizationClient.requireAllowed(
                    tenantId, workspaceId, repositoryConnectionId, userAccessToken, correlationId, DOCUMENT_AUTHOR_ACTION);
            if (!decision.appliesTo(tenantId, workspaceId, repositoryConnectionId, DOCUMENT_AUTHOR_ACTION)) {
                throw DocumentCreationException.authorizationUnavailable();
            }
            return decision;
        } catch (S01AuthorityException ex) {
            throw mapAuthorityException(ex);
        }
    }

    private static DocumentCreationException mapAuthorityException(S01AuthorityException ex) {
        return switch (ex.getKind()) {
            case UNAUTHENTICATED -> DocumentCreationException.unauthenticated();
            case FORBIDDEN -> DocumentCreationException.forbidden();
            case UNAVAILABLE -> DocumentCreationException.authorizationUnavailable();
        };
    }
}
