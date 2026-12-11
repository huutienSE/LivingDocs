package com.livingdocs.document.client;

import com.livingdocs.document.exception.*;
import com.livingdocs.document.model.AuthorizationDecision;
import com.livingdocs.document.model.DocumentVersion;
import com.livingdocs.document.model.S01AccessContext;
import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

@Component
public class S01PublishAuthorizationClient {
    public static final String ACTION = "DOCUMENT_PUBLISH";
    private final S01AccessContextClient contexts;
    private final S01FreshAuthorizationClient fresh;
    private final URI endpoint;

    public S01PublishAuthorizationClient(S01AccessContextClient contexts, S01FreshAuthorizationClient fresh,
            @Value("${livingdocs.approval.access-context-uri:${livingdocs.review.access-context-uri:}}") String uri,
            @Value("${livingdocs.approval.allow-insecure-http:${livingdocs.review.allow-insecure-http:false}}") boolean localHttp) {
        this.contexts = contexts;
        this.fresh = fresh;
        this.endpoint = S01AccessContextClient.endpoint(uri, localHttp);
    }

    public S01AccessContext resolve(Jwt jwt, String correlation) {
        try {
            return contexts.resolve(jwt, endpoint, correlation);
        } catch (S01AuthorityException error) {
            throw translate(error);
        }
    }

    public AuthorizationDecision requireAllowed(DocumentVersion version, String token, String correlation) {
        if (version.repositoryConnectionId() == null) {
            throw new PublishException(ReviewErrorCode.PUBLISH_FORBIDDEN, "Publish requires repository scope.");
        }
        try {
            return fresh.requireAllowed(version, token, correlation, ACTION);
        } catch (S01AuthorityException error) {
            throw translate(error);
        }
    }

    private static ReviewException translate(S01AuthorityException error) {
        return switch (error.getKind()) {
            case UNAUTHENTICATED -> new ReviewAuthenticationRequiredException();
            case FORBIDDEN -> new PublishException(ReviewErrorCode.PUBLISH_FORBIDDEN, "Publish permission is required.");
            case UNAVAILABLE -> new ApprovalAuthorizationUnavailableException();
        };
    }
}
