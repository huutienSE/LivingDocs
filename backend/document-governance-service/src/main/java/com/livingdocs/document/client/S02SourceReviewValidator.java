package com.livingdocs.document.client;

import com.livingdocs.document.dto.response.SourceValidationReceipt;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.mapper.SourceValidationMapper;
import com.livingdocs.document.model.*;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Production API-070 adapter. No head cache, redirects, retries, or GitHub credentials in S04. */
@Component
@ConditionalOnProperty(name = "livingdocs.source.enabled", havingValue = "true")
public class S02SourceReviewValidator implements SourceReviewValidator {
    private static final String VALIDATE_PATH = "/internal/v1/source/validate";
    private static final int MAX_BYTES = 262144;
    private final JsonMapper json;
    private final SourceValidationMapper mapper;
    private final URI tokens;
    private final URI validation;
    private final Path secret;
    private final Duration timeout;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    @Autowired
    public S02SourceReviewValidator(JsonMapper json, SourceValidationMapper mapper,
            @Value("${livingdocs.source.service-token-uri:}") String tokens,
            @Value("${livingdocs.source.validation-uri:}") String validation,
            @Value("${livingdocs.source.workload-secret-path:}") String secret,
            @Value("${livingdocs.source.timeout-seconds:17}") int timeoutSeconds) {
        this(json, mapper, tokens, validation, secret, timeoutSeconds, false);
    }

    // Loopback HTTP is exposed only to same-package transport tests, never via runtime configuration.
    S02SourceReviewValidator(JsonMapper json, SourceValidationMapper mapper, String tokens, String validation,
                            String secret, int timeoutSeconds, boolean testHttp) {
        this.json = json;
        this.mapper = mapper;
        this.tokens = endpoint(tokens, "/internal/v1/auth/service-tokens", testHttp);
        this.validation = endpoint(validation, VALIDATE_PATH, testHttp);
        this.secret = secret.isBlank() ? null : Path.of(secret);
        if (timeoutSeconds < 1 || timeoutSeconds > 30) throw new IllegalArgumentException("Source timeout must be 1-30 seconds.");
        this.timeout = Duration.ofSeconds(timeoutSeconds);
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public SourceReviewValidation validate(DocumentVersion version) {
        return validate(version, UUID.randomUUID().toString());
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public SourceReviewValidation validate(DocumentVersion version, String correlationId) {
        return validate(version, correlationId, null);
    }

    @Transactional(propagation = Propagation.NEVER)
    public SourceReviewValidation validateCandidate(DocumentVersion version, String correlationId,
                                                     JsonNode eventAuthority) {
        if (eventAuthority == null || !eventAuthority.isObject()
                || !"TRACKED_BRANCH".equals(version.sourceTargetKind())) throw unavailable();
        return validate(version, correlationId, eventAuthority);
    }

    @Transactional(propagation = Propagation.NEVER)
    public void requireCandidateScope(UUID tenant, UUID workspace, UUID repository, String correlationId) {
        try {
            sourceToken(tenant, workspace, repository, "source:candidate-validate", correlationId);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (Exception failure) {
            throw unavailable();
        }
    }

    private SourceReviewValidation validate(DocumentVersion version, String correlationId, JsonNode eventAuthority) {
        if (tokens == null || validation == null || secret == null || version.repositoryConnectionId() == null
                || version.sourceSha() == null || !version.sourceSha().matches("(?!0{40}$)[0-9a-fA-F]{40}")
                || !Set.of("TRACKED_BRANCH", "PR").contains(Objects.toString(version.sourceTargetKind(), ""))
                || version.sourceTargetRef() == null || version.sourceTargetRef().isBlank()
                || version.sourceConfigRevision() == null || version.sourceConfigRevision().isBlank()) throw unavailable();
        try {
            String token = sourceToken(version.tenantId(), version.workspaceId(), version.repositoryConnectionId(),
                    eventAuthority == null ? "source:validate" : "source:candidate-validate", correlationId);
            var body = (tools.jackson.databind.node.ObjectNode) json.valueToTree(mapper.toRequest(version));
            if (eventAuthority != null) body.set("eventAuthority", eventAuthority);
            Instant started = Instant.now();
            var response = post(validation, "Bearer " + token, body, correlationId, timeout);
            String mediaType = response.headers().firstValue("Content-Type").orElse("").split(";", 2)[0].trim();
            if (response.statusCode() != 200) {
                if ("application/problem+json".equalsIgnoreCase(mediaType)) {
                    String code = json.readTree(response.body()).path("code").asString("");
                    if (response.statusCode() == 409 && Set.of("STALE_SHA", "CONFIG_CHANGED", "CONNECTION_INACTIVE").contains(code)
                            || response.statusCode() == 404 && Set.of("UNKNOWN_REF", "UNKNOWN_CONNECTION").contains(code)) {
                        throw new SourceChangedException(response.statusCode() == 409 && "STALE_SHA".equals(code));
                    }
                }
                throw unavailable();
            }
            var payload = data(response, "SOURCE_VALIDATED");
            var eventAuthorityVerified = payload.path("eventAuthorityVerified");
            if (eventAuthority != null && (!eventAuthorityVerified.isBoolean()
                    || !eventAuthorityVerified.asBoolean())) throw unavailable();
            // Reject JSON coercions (e.g. numeric sourceRevision) and non-canonical UUID strings.
            for (String field : List.of("validationStatus", "reason", "targetKind", "targetRef", "validatedHeadSha",
                    "configRevision", "sourceRevision", "checkedAt", "expiresAt")) text(payload.path(field));
            for (String field : List.of("validationId", "tenantId", "workspaceId", "repositoryConnectionId")) {
                String value = text(payload.path(field));
                if (!value.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) throw unavailable();
            }
            var receipt = json.treeToValue(payload, SourceValidationReceipt.class);
            Instant now = Instant.now();
            if (!"PASS".equals(receipt.getValidationStatus()) || !"CURRENT".equals(receipt.getReason())
                    || receipt.getValidationId() == null || !version.tenantId().equals(receipt.getTenantId())
                    || !version.workspaceId().equals(receipt.getWorkspaceId())
                    || !version.repositoryConnectionId().equals(receipt.getRepositoryConnectionId())
                    || !version.sourceTargetKind().equals(receipt.getTargetKind())
                    || !version.sourceTargetRef().equals(receipt.getTargetRef())
                    || !version.sourceConfigRevision().equals(receipt.getConfigRevision())
                    || !version.sourceSha().equalsIgnoreCase(receipt.getValidatedHeadSha())
                    || receipt.getSourceRevision() == null || !receipt.getSourceRevision().matches("[1-9][0-9]{0,18}")
                    || receipt.getCheckedAt() == null || receipt.getCheckedAt().isBefore(started.minusSeconds(5))
                    || receipt.getCheckedAt().isAfter(now) || receipt.getExpiresAt() == null
                    || !receipt.getExpiresAt().isAfter(now) || !receipt.getExpiresAt().isAfter(receipt.getCheckedAt())
                    || receipt.getExpiresAt().isAfter(receipt.getCheckedAt().plusSeconds(30))) throw unavailable();
            var result = mapper.toValidation(receipt, version);
            result.requireMatches(version, now);
            return result;
        } catch (ReviewException failure) {
            throw failure;
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (Exception failure) {
            // Never expose tokens, secret paths, provider bodies or transport errors in public Problems.
            throw unavailable();
        }
    }

    private String sourceToken(UUID tenant, UUID workspace, UUID repository, String operation, String correlation)
            throws Exception {
        if (tokens == null || secret == null) throw unavailable();
        String credential = Files.readString(secret, StandardCharsets.UTF_8).strip();
        if (credential.isBlank()) throw unavailable();
        String basic = Base64.getEncoder().encodeToString(("s04:" + credential).getBytes(StandardCharsets.UTF_8));
        var issuance = json.createObjectNode().put("audience", "livingdocs-s02-internal")
                .put("operation", operation).put("method", "POST").put("path", VALIDATE_PATH)
                .put("tenantId", tenant.toString()).put("workspaceId", workspace.toString())
                .put("repositoryConnectionId", repository.toString());
        var issued = data(post(tokens, "Basic " + basic, issuance, correlation, Duration.ofSeconds(3)),
                "SERVICE_TOKEN_ISSUED");
        if (!"Bearer".equals(text(issued.path("tokenType"))) || !issued.path("expiresIn").isIntegralNumber()
                || !issued.path("expiresIn").canConvertToLong() || issued.path("expiresIn").asLong() <= 0
                || issued.path("expiresIn").asLong() > 60) throw unavailable();
        return text(issued.path("accessToken"));
    }

    private HttpResponse<byte[]> post(URI uri, String auth, Object body, String correlation, Duration budget) throws Exception {
        var request = HttpRequest.newBuilder(uri).timeout(budget).header("Authorization", auth)
                .header("Content-Type", "application/json").header("Accept", "application/json, application/problem+json")
                .header("X-Correlation-ID", correlation).header("Cache-Control", "no-store")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
        var pending = http.sendAsync(request, ignored -> new LimitedBodySubscriber());
        try {
            return pending.get(budget.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException | TimeoutException failure) {
            pending.cancel(true);
            throw failure;
        }
    }

    private JsonNode data(HttpResponse<byte[]> response, String code) {
        if (response.statusCode() != 200 || !"application/json".equalsIgnoreCase(response.headers()
                .firstValue("Content-Type").orElse("").split(";", 2)[0].trim())) throw unavailable();
        var root = json.readTree(response.body());
        if (!code.equals(text(root.path("code"))) || !root.path("data").isObject()) throw unavailable();
        return root.path("data");
    }

    private static String text(JsonNode value) {
        if (!value.isString() || value.asString().isBlank()) throw unavailable();
        return value.asString();
    }

    private static URI endpoint(String value, String path, boolean testHttp) {
        if (value.isBlank()) return null;
        var uri = URI.create(value);
        boolean loopback = testHttp && "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost());
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !("https".equals(uri.getScheme()) || loopback) || !path.equals(uri.getPath())) {
            throw new IllegalArgumentException("Source endpoints require HTTPS and the canonical internal path.");
        }
        return uri;
    }

    private static SourceValidationUnavailableException unavailable() { return SourceReviewValidation.unavailable(); }

    private static final class LimitedBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private Flow.Subscription subscription;
        @Override public CompletionStage<byte[]> getBody() { return body; }
        @Override public void onSubscribe(Flow.Subscription value) { subscription = value; value.request(1); }
        @Override public void onNext(List<ByteBuffer> buffers) {
            for (var buffer : buffers) {
                if (buffer.remaining() > MAX_BYTES - bytes.size()) {
                    subscription.cancel(); body.completeExceptionally(unavailable()); return;
                }
                byte[] chunk = new byte[buffer.remaining()]; buffer.get(chunk); bytes.writeBytes(chunk);
            }
            subscription.request(1);
        }
        @Override public void onError(Throwable failure) { body.completeExceptionally(failure); }
        @Override public void onComplete() { body.complete(bytes.toByteArray()); }
    }
}
