package com.livingdocs.document.client;

import com.livingdocs.document.exception.*;
import com.livingdocs.document.model.DocumentVersion;
import com.livingdocs.document.model.AuthorizationDecision;
import java.net.URI;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** S04 consumer of the S01 PR2 contract. Never caches ALLOW or falls back to API-038. */
@Component
public class S01FreshAuthorizationClient {
    private static final String EVALUATE_PATH = "/internal/v1/authorization/evaluate";
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(3);
    private final JsonMapper json;
    private final URI tokenEndpoint;
    private final URI evaluationEndpoint;
    private final Path secretPath;

    public S01FreshAuthorizationClient(JsonMapper json,
            @Value("${livingdocs.authorization.service-token-uri:${livingdocs.review.service-token-uri:}}") String tokenUri,
            @Value("${livingdocs.authorization.authorization-uri:${livingdocs.review.authorization-uri:}}") String evaluationUri,
            @Value("${livingdocs.authorization.workload-secret-path:${livingdocs.review.workload-secret-path:}}") String secret,
            @Value("${livingdocs.authorization.allow-insecure-http:${livingdocs.review.allow-insecure-http:false}}") boolean localHttp) {
        this.json = json;
        tokenEndpoint = endpoint(tokenUri, localHttp);
        evaluationEndpoint = endpoint(evaluationUri, localHttp);
        if (tokenEndpoint != null && evaluationEndpoint != null
                && (!tokenEndpoint.getScheme().equals(evaluationEndpoint.getScheme())
                || !tokenEndpoint.getAuthority().equals(evaluationEndpoint.getAuthority()))) {
            throw new IllegalArgumentException("S01 internal endpoints must use the same trusted origin.");
        }
        secretPath = secret.isBlank() ? null : Path.of(secret);
    }

    @Transactional(propagation = Propagation.NEVER)
    public AuthorizationDecision requireAllowed(DocumentVersion version, String userAccessToken,
                                                       String correlationId, String action) {
        if (version == null) throw unavailable();
        return requireAllowed(version.tenantId(), version.workspaceId(), version.repositoryConnectionId(),
                userAccessToken, correlationId, action);
    }

    @Transactional(propagation = Propagation.NEVER)
    public AuthorizationDecision requireAllowed(UUID tenantId, UUID workspaceId, UUID repositoryConnectionId,
                                                       String userAccessToken, String correlationId, String action) {
        if (!Set.of("COLLECTION_CREATE", "DOCUMENT_AUTHOR", "DOCUMENT_STAFF_REVIEW", "DOCUMENT_FINAL_APPROVE", "DOCUMENT_PUBLISH")
                .contains(action)) throw unavailable();
        boolean workspaceAction = "COLLECTION_CREATE".equals(action);
        if (tenantId == null || workspaceId == null || workspaceAction != (repositoryConnectionId == null)
                || tokenEndpoint == null || evaluationEndpoint == null
                || secretPath == null || userAccessToken == null || userAccessToken.isBlank()) throw unavailable();
        try {
            String actorHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(userAccessToken.getBytes(StandardCharsets.US_ASCII)));
            var issuance = json.createObjectNode();
            issuance.put("audience", "livingdocs-s01-internal");
            issuance.put("operation", "authorization:evaluate");
            issuance.put("method", "POST");
            issuance.put("path", EVALUATE_PATH);
            issuance.put("tenantId", tenantId.toString());
            issuance.put("workspaceId", workspaceId.toString());
            if (!workspaceAction) issuance.put("repositoryConnectionId", repositoryConnectionId.toString());
            issuance.put("action", action);
            issuance.put("actorTokenSha256", actorHash);
            String assertion = issueToken(issuance, correlationId);
            var evaluation = json.createObjectNode();
            evaluation.put("action", action);
            evaluation.put("tenantId", tenantId.toString());
            evaluation.put("workspaceId", workspaceId.toString());
            if (!workspaceAction) evaluation.put("repositoryConnectionId", repositoryConnectionId.toString());
            Instant started = Instant.now();
            var response = post(evaluationEndpoint, "Bearer " + userAccessToken, assertion, evaluation, correlationId);
            if (response.statusCode() == 401) {
                var problem = json.readTree(response.body());
                if ("UNAUTHENTICATED".equals(problem.path("code").asString()))
                    throw S01AuthorityException.unauthenticated();
            }
            var result = data(response, "AUTHORIZATION_EVALUATED");
            if (!action.equals(text(result.path("action")))
                    || !tenantId.equals(uuid(result.path("tenantId")))
                    || !workspaceId.equals(uuid(result.path("workspaceId")))
                    || (workspaceAction ? !result.path("repositoryConnectionId").isNull()
                            : !repositoryConnectionId.equals(uuid(result.path("repositoryConnectionId"))))) throw unavailable();
            UUID decisionId = uuid(result.path("decisionId"));
            Instant evaluated = Instant.parse(text(result.path("evaluatedAt")));
            // Allow bounded clock skew, but do not accept a cached decision predating this request.
            if (evaluated.isBefore(started.minusSeconds(5)) || evaluated.isAfter(Instant.now().plusSeconds(5))) throw unavailable();
            String decision = text(result.path("decision"));
            if ("DENY".equals(decision)) throw S01AuthorityException.forbidden();
            if (!"ALLOW".equals(decision) || !result.path("reasonCode").isNull()
                    || !result.path("authzRevision").isIntegralNumber()
                    || !result.path("authzRevision").canConvertToLong() || result.path("authzRevision").asLong() < 0) throw unavailable();
            return new AuthorizationDecision(decisionId, action, tenantId, workspaceId,
                    repositoryConnectionId, result.path("authzRevision").asLong(), evaluated);
        } catch (S01AuthorityException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (Exception ex) {
            // Never include upstream bodies, tokens, Basic credentials or secret paths in errors.
            throw unavailable();
        }
    }

    @Transactional(propagation = Propagation.NEVER)
    public String issueSourceResolveToken(DocumentDraftSourceResolver.Scope scope, String correlationId) {
        return issueScopedToken(scope, correlationId, "livingdocs-s02-internal", "source:resolve",
                S02DocumentDraftSourceResolver.RESOLVE_PATH);
    }

    @Transactional(propagation = Propagation.NEVER)
    public String issueSourceContentToken(DocumentDraftSourceResolver.Scope scope, String correlationId) {
        return issueScopedToken(scope, correlationId, "livingdocs-s02-internal", "source:content",
                S02DocumentSourcePathInspector.CONTENT_PATH);
    }

    @Transactional(propagation = Propagation.NEVER)
    public String issueRevalidationToken(DocumentVersion version, String correlationId) {
        var scope = new DocumentDraftSourceResolver.Scope(version.tenantId(), version.workspaceId(),
                version.repositoryConnectionId());
        return issueScopedToken(scope, correlationId, "livingdocs-s03-internal", "revalidation:impact",
                S03RevalidationClient.PATH);
    }

    private String issueScopedToken(DocumentDraftSourceResolver.Scope scope, String correlationId,
                                    String audience, String operation, String path) {
        if (tokenEndpoint == null || secretPath == null) throw unavailable();
        try {
            var issuance = json.createObjectNode()
                    .put("audience", audience).put("operation", operation)
                    .put("method", "POST").put("path", path)
                    .put("tenantId", scope.tenantId().toString()).put("workspaceId", scope.workspaceId().toString())
                    .put("repositoryConnectionId", scope.repositoryConnectionId().toString());
            return issueToken(issuance, correlationId);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (Exception ex) {
            throw unavailable();
        }
    }

    private String issueToken(JsonNode issuance, String correlationId) throws Exception {
        String secret = Files.readString(secretPath, StandardCharsets.UTF_8).strip();
        if (secret.isEmpty()) throw unavailable();
        String basic = Base64.getEncoder().encodeToString(("s04:" + secret).getBytes(StandardCharsets.UTF_8));
        var token = data(post(tokenEndpoint, "Basic " + basic, null, issuance, correlationId),
                "SERVICE_TOKEN_ISSUED");
        if (!"Bearer".equals(text(token.path("tokenType")))
                || !token.path("expiresIn").isIntegralNumber() || !token.path("expiresIn").canConvertToLong()
                || token.path("expiresIn").asLong() <= 0 || token.path("expiresIn").asLong() > 60) throw unavailable();
        return text(token.path("accessToken"));
    }

    private HttpResponse<byte[]> post(URI uri, String authorization, String assertion, JsonNode body,
                                       String correlationId) throws Exception {
        return InternalJsonHttp.post(uri, authorization, assertion,
                json.writeValueAsString(body), correlationId, REQUEST_TIMEOUT);
    }

    private JsonNode data(HttpResponse<byte[]> response, String code) {
        if (response.statusCode() != 200 || !InternalJsonHttp.hasMediaType(response, "application/json")) throw unavailable();
        var root = json.readTree(response.body());
        if (!code.equals(text(root.path("code"))) || !root.path("data").isObject()) throw unavailable();
        return root.path("data");
    }

    private static URI endpoint(String value, boolean localHttp) {
        if (value.isBlank()) return null;
        URI uri = URI.create(value);
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !("https".equals(uri.getScheme()) || localHttp && "http".equals(uri.getScheme())))
            throw new IllegalArgumentException("S01 internal endpoints require HTTPS; local HTTP must be explicit.");
        return uri;
    }

    private static String text(JsonNode value) {
        if (!value.isString() || value.asString().isBlank()) throw unavailable();
        return value.asString();
    }

    private static UUID uuid(JsonNode value) {
        String text = text(value);
        UUID id = UUID.fromString(text);
        if (!id.toString().equalsIgnoreCase(text)) throw unavailable();
        return id;
    }

    private static S01AuthorityException unavailable() {
        return S01AuthorityException.unavailable();
    }

}
