package com.livingdocs.document.client;

import com.livingdocs.document.exception.*;
import com.livingdocs.document.security.ActorContext;
import java.net.URI;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/**
 * Maps the shared S01 API-038 snapshot to the Manager use cases. The snapshot is used for scope only;
 * write paths additionally call S01 API-039 (fresh authorization) through S01FreshReviewAuthorizationClient.
 */
@Component
public class S01ApprovalAuthorizationClient {
    private static final String FINAL_APPROVE_PERMISSION = "DOCUMENT_FINAL_APPROVE";
    private final S01AccessContextClient authority;
    private final URI endpoint;

    public S01ApprovalAuthorizationClient(S01AccessContextClient authority,
            @Value("${livingdocs.review.access-context-uri:}") String uri,
            @Value("${livingdocs.review.allow-insecure-http:false}") boolean localHttp) {
        this.authority = authority;
        this.endpoint = S01AccessContextClient.endpoint(uri, localHttp);
    }

    /** Manager write context: only grants that carry MANAGER and DOCUMENT_FINAL_APPROVE. */
    public ActorContext resolveManager(Jwt jwt) {
        return toContext(jwt, true);
    }

    /** Read context for approval history: every grant, scope-checked per document by the caller. */
    public ActorContext resolveDocumentScope(Jwt jwt) {
        return toContext(jwt, false);
    }

    private ActorContext toContext(Jwt jwt, boolean managerOnly) {
        try {
            var snapshot = authority.resolve(jwt, endpoint);
            return new ActorContext(snapshot.identityId(), snapshot.tenantId(), snapshot.grants().stream()
                    .filter(g -> !managerOnly || g.roles().contains("MANAGER") && g.permissions().contains(FINAL_APPROVE_PERMISSION))
                    .map(g -> new ActorContext.WorkspaceGrant(g.workspaceId(), g.roles(), g.repositoryIds()))
                    .collect(Collectors.toSet()));
        } catch (S01AuthorityException e) {
            throw switch (e.getKind()) {
                case UNAUTHENTICATED -> new ReviewAuthenticationRequiredException();
                case FORBIDDEN -> new InsufficientApprovalScopeException();
                case UNAVAILABLE -> new ReviewAuthorizationUnavailableException();
            };
        }
    }
}
