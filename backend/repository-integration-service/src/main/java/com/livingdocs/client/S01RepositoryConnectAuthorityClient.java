package com.livingdocs.client;

import com.livingdocs.config.GitHubAuthorizationProperties;
import com.livingdocs.config.RepositoryConnectionProperties;
import com.livingdocs.exception.GitHubAuthorizationException;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.GitHubAuthorizationDeadline;
import com.livingdocs.model.GitHubAuthorizationError;
import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.S01AccessSnapshot;
import com.livingdocs.model.S01RepositoryConnectAuthorization;
import com.livingdocs.service.S01RepositoryConnectAuthority;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Enforces D02 S01 authorization for API-047:
 * API-038 fresh actor context + scoped S02 Service JWT + API-039 REPOSITORY_CONNECT evaluation.
 */
@Component
public class S01RepositoryConnectAuthorityClient implements S01RepositoryConnectAuthority, AutoCloseable {

    private static final String EVALUATE_PATH = "/internal/v1/authorization/evaluate";
    private static final String ACTION = "REPOSITORY_CONNECT";
    private static final int MAX_RESPONSE_BYTES = 256 * 1024;
    private static final int MAX_SECRET_BYTES = 256;
    private static final Set<Integer> TRANSIENT_STATUSES = Set.of(502, 503, 504);

    private final S01AccessContextClient accessContextClient;
    private final GitHubAuthorizationProperties authProps;
    private final RepositoryConnectionProperties repoProps;
    private final GitHubAuthorizationIo io;
    private final JsonMapper json;
    private final HttpClient transport;

    public S01RepositoryConnectAuthorityClient(S01AccessContextClient accessContextClient,
                                               GitHubAuthorizationProperties authProps,
                                               RepositoryConnectionProperties repoProps,
                                               GitHubAuthorizationIo io,
                                               JsonMapper json) {
        this.accessContextClient = accessContextClient;
        this.authProps = authProps;
        this.repoProps = repoProps;
        this.io = io;
        this.json = json;
        Duration connectTimeout = clampTimeout(repoProps.getS01ConnectTimeout(), Duration.ofMillis(500));
        this.transport = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public S01RepositoryConnectAuthorization authorize(GitHubAuthorizationUser actor, UUID workspaceId, String correlationId) {
        if (actor == null || workspaceId == null || actor.getBearerToken() == null || actor.getBearerToken().isBlank()) {
            throw new RepositoryConnectionException(RepositoryConnectionError.UNAUTHENTICATED);
        }

        S01AccessSnapshot snapshot = readAccessContext(actor, correlationId);
        UUID tenantId = snapshot.getTenantId();
        if (tenantId == null || !snapshot.getWorkspaceGrants().containsKey(workspaceId)) {
            throw new RepositoryConnectionException(RepositoryConnectionError.FORBIDDEN_SCOPE);
        }

        URI tokenEndpoint = resolveEndpoint(repoProps.getS01ServiceTokenUri(), "/internal/v1/auth/service-tokens");
        URI evaluateEndpoint = resolveEndpoint(repoProps.getS01EvaluateUri(), EVALUATE_PATH);
        if (!tokenEndpoint.getScheme().equals(evaluateEndpoint.getScheme())
                || !tokenEndpoint.getAuthority().equals(evaluateEndpoint.getAuthority())) {
            throw unavailable();
        }

        String workloadSecret = readWorkloadSecret();
        String actorTokenSha256 = sha256Hex(actor.getBearerToken());
        String serviceJwt = issueServiceToken(tokenEndpoint, workloadSecret, tenantId, workspaceId, actorTokenSha256, correlationId, ACTION, null);
        return evaluateRepositoryConnect(evaluateEndpoint, actor, serviceJwt, tenantId, workspaceId, correlationId, ACTION, null);
    }

    public UUID tenant(GitHubAuthorizationUser actor, String correlationId) {
        return readAccessContext(actor, correlationId).getTenantId();
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void authorizeRepository(GitHubAuthorizationUser actor, UUID tenant, UUID workspace, UUID repository,
                                    String action, String correlation) {
        if (!Set.of("TRACKED_BRANCH_READ", "TRACKED_BRANCH_CONFIGURE").contains(action)
                || !tenant.equals(tenant(actor, correlation))) throw unavailable();
        URI token = resolveEndpoint(repoProps.getS01ServiceTokenUri(), "/internal/v1/auth/service-tokens");
        URI evaluate = resolveEndpoint(repoProps.getS01EvaluateUri(), EVALUATE_PATH);
        if (!token.getScheme().equals(evaluate.getScheme()) || !token.getAuthority().equals(evaluate.getAuthority()))
            throw unavailable();
        String assertion = issueServiceToken(token, readWorkloadSecret(), tenant, workspace,
                sha256Hex(actor.getBearerToken()), correlation, action, repository);
        evaluateRepositoryConnect(evaluate, actor, assertion, tenant, workspace, correlation, action, repository);
    }

    private S01AccessSnapshot readAccessContext(GitHubAuthorizationUser actor, String correlationId) {
        try {
            return accessContextClient.read(actor, correlationId);
        } catch (GitHubAuthorizationException ex) {
            if (ex.getError() == GitHubAuthorizationError.UNAUTHENTICATED) {
                throw new RepositoryConnectionException(RepositoryConnectionError.UNAUTHENTICATED);
            }
            if (ex.getError() == GitHubAuthorizationError.FORBIDDEN_SCOPE) {
                throw new RepositoryConnectionException(RepositoryConnectionError.FORBIDDEN_SCOPE);
            }
            throw unavailable();
        }
    }

    private String issueServiceToken(URI endpoint, String secret, UUID tenantId, UUID workspaceId,
                                     String actorTokenSha256, String correlationId, String action, UUID repositoryId) {
        String workloadId = repoProps.getS01WorkloadId();
        if (workloadId == null || workloadId.isBlank()) {
            throw unavailable();
        }
        String basic = Base64.getEncoder().encodeToString((workloadId + ":" + secret).getBytes(StandardCharsets.UTF_8));
        var request = new java.util.HashMap<String, Object>(Map.of(
                "audience", "livingdocs-s01-internal",
                "operation", "authorization:evaluate",
                "method", "POST",
                "path", EVALUATE_PATH,
                "tenantId", tenantId.toString(),
                "workspaceId", workspaceId.toString(),
                "action", action,
                "actorTokenSha256", actorTokenSha256));
        if (repositoryId != null) request.put("repositoryConnectionId", repositoryId.toString());
        String body = writeJson(request);

        return withTransientRetry(() -> {
            HttpResponse<byte[]> response = sendPost(endpoint, "Basic " + basic, null, body, correlationId);
            if (TRANSIENT_STATUSES.contains(response.statusCode())) {
                throw new TransientDependencyException();
            }
            JsonNode data = parseEnvelope(response, "SERVICE_TOKEN_ISSUED");
            if (!"Bearer".equals(requiredText(data.path("tokenType")))
                    || !data.path("expiresIn").isIntegralNumber()
                    || !data.path("expiresIn").canConvertToLong()) {
                throw unavailable();
            }
            long expiresIn = data.path("expiresIn").asLong();
            if (expiresIn <= 0 || expiresIn > 60) {
                throw unavailable();
            }
            return requiredText(data.path("accessToken"));
        });
    }

    private S01RepositoryConnectAuthorization evaluateRepositoryConnect(URI endpoint, GitHubAuthorizationUser actor,
                                                                       String serviceJwt, UUID tenantId, UUID workspaceId,
                                                                       String correlationId, String action, UUID repositoryId) {
        var request = new java.util.HashMap<String, Object>(Map.of(
                "action", action,
                "tenantId", tenantId.toString(),
                "workspaceId", workspaceId.toString()));
        if (repositoryId != null) request.put("repositoryConnectionId", repositoryId.toString());
        String body = writeJson(request);

        return withTransientRetry(() -> {
            Instant started = Instant.now();
            HttpResponse<byte[]> response = sendPost(
                    endpoint,
                    "Bearer " + actor.getBearerToken(),
                    "Bearer " + serviceJwt,
                    body,
                    correlationId);

            if (response.statusCode() == 401) {
                if (isUnauthenticatedProblem(response)) {
                    throw new RepositoryConnectionException(RepositoryConnectionError.UNAUTHENTICATED);
                }
                throw unavailable();
            }
            if (TRANSIENT_STATUSES.contains(response.statusCode())) {
                throw new TransientDependencyException();
            }

            JsonNode data = parseEnvelope(response, "AUTHORIZATION_EVALUATED");
            if (!action.equals(requiredText(data.path("action")))
                    || !tenantId.equals(parseUuid(data.path("tenantId")))
                    || !workspaceId.equals(parseUuid(data.path("workspaceId")))) {
                throw unavailable();
            }
            JsonNode repoNode = data.path("repositoryConnectionId");
            if (repositoryId == null ? (!repoNode.isMissingNode() && !repoNode.isNull())
                    : !repositoryId.equals(parseUuid(repoNode))) {
                throw unavailable();
            }
            UUID decisionId = parseUuid(data.path("decisionId"));
            if (!data.path("authzRevision").isIntegralNumber() || !data.path("authzRevision").canConvertToLong()) {
                throw unavailable();
            }
            long authzRevision = data.path("authzRevision").asLong();
            if (authzRevision < 0) {
                throw unavailable();
            }
            Instant evaluatedAt = parseInstant(data.path("evaluatedAt"));
            if (evaluatedAt.isBefore(started.minusSeconds(5)) || evaluatedAt.isAfter(Instant.now().plusSeconds(5))) {
                throw unavailable();
            }

            String decision = requiredText(data.path("decision"));
            if ("DENY".equals(decision)) {
                throw new RepositoryConnectionException(RepositoryConnectionError.FORBIDDEN_SCOPE);
            }
            JsonNode reasonCode = data.path("reasonCode");
            if (!"ALLOW".equals(decision) || (!reasonCode.isMissingNode() && !reasonCode.isNull())) {
                throw unavailable();
            }
            return new S01RepositoryConnectAuthorization(
                    actor.getIdentityId(), tenantId, workspaceId, authzRevision, decisionId, evaluatedAt);
        });
    }

    private HttpResponse<byte[]> sendPost(URI uri, String authorization, String assertion, String jsonBody, String correlationId) {
        Duration budget = effectiveCallTimeout();
        try {
            return io.call(budget, GitHubAuthorizationError.AUTHORIZATION_CONTEXT_UNAVAILABLE, () -> {
                Duration perAttempt = Duration.ofNanos(Math.max(1_000_000L, GitHubAuthorizationDeadline.bound(budget)));
                var builder = HttpRequest.newBuilder(uri)
                        .timeout(perAttempt)
                        .header("Authorization", authorization)
                        .header("Accept", "application/json, application/problem+json")
                        .header("Content-Type", "application/json")
                        .header("Cache-Control", "no-store")
                        .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
                if (correlationId != null && !correlationId.isBlank()) {
                    builder.header("X-Correlation-ID", correlationId);
                }
                if (assertion != null) {
                    builder.header("X-LD-Service-Assertion", assertion);
                }
                try {
                    HttpResponse<byte[]> response = transport.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
                    if (response.body() != null && response.body().length > MAX_RESPONSE_BYTES) {
                        throw unavailable();
                    }
                    return response;
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new TransientDependencyException();
                } catch (IOException ex) {
                    throw new TransientDependencyException();
                }
            });
        } catch (GitHubAuthorizationException ex) {
            throw unavailable();
        }
    }

    private <T> T withTransientRetry(Supplier<T> call) {
        int maxRetries = Math.max(0, Math.min(3, repoProps.getMaxTransientRetries()));
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            try {
                GitHubAuthorizationDeadline.check();
                return call.get();
            } catch (GitHubAuthorizationException deadlineExpired) {
                throw unavailable();
            } catch (TransientDependencyException transientFailure) {
                if (attempt == maxRetries) {
                    throw unavailable();
                }
            }
        }
        throw unavailable();
    }

    private boolean isUnauthenticatedProblem(HttpResponse<byte[]> response) {
        if (!hasMediaType(response, "application/problem+json")) {
            return false;
        }
        try {
            JsonNode problem = json.readTree(response.body());
            return problem != null && "UNAUTHENTICATED".equals(problem.path("code").asString(""));
        } catch (JacksonException ex) {
            return false;
        }
    }

    private JsonNode parseEnvelope(HttpResponse<byte[]> response, String expectedCode) {
        if (response.statusCode() != 200 || !hasMediaType(response, "application/json")) {
            throw unavailable();
        }
        try {
            JsonNode root = json.readTree(response.body());
            if (root == null || !expectedCode.equals(requiredText(root.path("code"))) || !root.path("data").isObject()) {
                throw unavailable();
            }
            return root.path("data");
        } catch (JacksonException ex) {
            throw unavailable();
        }
    }

    private URI resolveEndpoint(String explicit, String defaultPath) {
        try {
            URI uri;
            if (explicit != null && !explicit.isBlank()) {
                uri = authProps.trustedUri(explicit);
            } else {
                URI base = authProps.trustedUri(authProps.getS01BaseUri());
                if (!base.getPath().isEmpty() && !"/".equals(base.getPath())) {
                    throw unavailable();
                }
                uri = base.resolve(defaultPath);
            }
            return uri;
        } catch (RuntimeException ex) {
            throw unavailable();
        }
    }

    private String readWorkloadSecret() {
        String configuredPath = repoProps.getS01WorkloadSecretPath();
        if (configuredPath == null || configuredPath.isBlank()) {
            throw unavailable();
        }
        try {
            byte[] bytes;
            try (var input = Files.newInputStream(Path.of(configuredPath))) {
                bytes = input.readNBytes(MAX_SECRET_BYTES + 1);
            }
            if (bytes.length > MAX_SECRET_BYTES) {
                throw unavailable();
            }
            String secret = new String(bytes, StandardCharsets.UTF_8).strip();
            if (secret.isEmpty()) {
                throw unavailable();
            }
            return secret;
        } catch (IOException | RuntimeException ex) {
            throw unavailable();
        }
    }

    private Duration effectiveCallTimeout() {
        return clampTimeout(repoProps.getS01CallTimeout(), Duration.ofMillis(2000));
    }

    private static Duration clampTimeout(Duration value, Duration fallback) {
        if (value == null || value.isZero() || value.isNegative()) {
            return fallback;
        }
        if (value.compareTo(Duration.ofMillis(100)) < 0) {
            return Duration.ofMillis(100);
        }
        if (value.compareTo(Duration.ofSeconds(6)) > 0) {
            return Duration.ofSeconds(6);
        }
        return value;
    }

    private String writeJson(Map<String, Object> payload) {
        try {
            return json.writeValueAsString(payload);
        } catch (JacksonException ex) {
            throw unavailable();
        }
    }

    private static boolean hasMediaType(HttpResponse<?> response, String expected) {
        String raw = response.headers().firstValue("Content-Type").orElse("");
        return raw.split(";", 2)[0].trim().equalsIgnoreCase(expected);
    }

    private static String requiredText(JsonNode node) {
        if (!node.isString() || node.asString().isBlank()) {
            throw unavailable();
        }
        return node.asString();
    }

    private static UUID parseUuid(JsonNode node) {
        String raw = requiredText(node);
        try {
            UUID parsed = UUID.fromString(raw);
            if (!parsed.toString().equalsIgnoreCase(raw) || parsed.equals(new UUID(0, 0))) {
                throw unavailable();
            }
            return parsed;
        } catch (IllegalArgumentException ex) {
            throw unavailable();
        }
    }

    private static Instant parseInstant(JsonNode node) {
        try {
            return Instant.parse(requiredText(node));
        } catch (RuntimeException ex) {
            throw unavailable();
        }
    }

    private static String sha256Hex(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw unavailable();
        }
    }

    private static RepositoryConnectionException unavailable() {
        return new RepositoryConnectionException(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE);
    }

    @Override
    public void close() {
        transport.shutdownNow();
    }

    private static final class TransientDependencyException extends RuntimeException {
    }
}
