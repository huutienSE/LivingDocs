package com.livingdocs.document.client;

import com.livingdocs.document.exception.SourceValidationUnavailableException;
import com.livingdocs.document.model.SourceReviewValidation;
import com.livingdocs.document.repository.ApprovalAttributionRepository.SourceBindingRow;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * S04 consumer of S02 API-070 (POST /internal/v1/source/validate). Fail-closed: any missing configuration,
 * transport error, non-200 response or receipt that does not match the bound source returns 503.
 * The S02 service-credential scheme is not yet fixed in the contract; this client sends a pre-issued
 * workload bearer token read from a file, which must be confirmed with S02 before deployment.
 */
@Component
public class S02SourceValidationClient {
    private static final String VALIDATE_PATH = "/internal/v1/source/validate";
    private static final String RESULT_CODE = "SOURCE_VALIDATED";
    private static final int MAX_RESPONSE_BYTES = 262144;
    private final JsonMapper json;
    private final URI endpoint;
    private final Path tokenPath;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public S02SourceValidationClient(JsonMapper json,
            @Value("${livingdocs.approval.source-validate-uri:}") String uri,
            @Value("${livingdocs.approval.source-token-path:}") String tokenPath,
            @Value("${livingdocs.approval.allow-insecure-http:false}") boolean localHttp) {
        this.json = json;
        this.endpoint = endpoint(uri, localHttp);
        this.tokenPath = tokenPath == null || tokenPath.isBlank() ? null : Path.of(tokenPath);
    }

    /** Called outside the decision transaction; the caller re-checks expiry and SHA inside it. */
    public SourceReviewValidation validate(UUID tenantId, UUID workspaceId, UUID versionId, long versionRevision,
                                           UUID repositoryConnectionId, String boundHeadSha,
                                           SourceBindingRow binding, String correlationId) {
        if (endpoint == null || tokenPath == null || binding == null || binding.targetKind() == null) {
            throw unavailable();
        }
        try {
            String token = Files.readString(tokenPath, StandardCharsets.UTF_8).strip();
            if (token.isEmpty()) throw unavailable();
            var body = json.createObjectNode();
            body.put("repositoryConnectionId", repositoryConnectionId.toString());
            body.put("targetKind", binding.targetKind());
            body.put("targetRef", binding.targetRef());
            body.put("boundHeadSha", boundHeadSha);
            body.put("configRevision", binding.configRevision());
            var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(3))
                    .header("Authorization", "Bearer " + token).header("Accept", "application/json")
                    .header("Content-Type", "application/json").header("Cache-Control", "no-store")
                    .header("X-Correlation-ID", correlationId)
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                    .build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200 || response.body().length > MAX_RESPONSE_BYTES) throw unavailable();
            var root = json.readTree(response.body());
            if (!RESULT_CODE.equals(text(root.path("code"))) || !root.path("data").isObject()) throw unavailable();
            var data = root.path("data");
            // The receipt must describe the exact binding we asked S02 to validate.
            if (!repositoryConnectionId.equals(uuid(data.path("repositoryConnectionId")))
                    || !binding.configRevision().equals(text(data.path("configRevision")))) {
                throw unavailable();
            }
            return new SourceReviewValidation(
                    text(data.path("validationId")), tenantId, workspaceId, versionId, versionRevision,
                    repositoryConnectionId, text(data.path("validatedHeadSha")),
                    Instant.parse(text(data.path("checkedAt"))), Instant.parse(text(data.path("expiresAt"))));
        } catch (SourceValidationUnavailableException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException | RuntimeException ex) {
            // Never include upstream bodies, tokens or file paths in the error.
            throw unavailable();
        }
    }

    private static URI endpoint(String value, boolean localHttp) {
        if (value == null || value.isBlank()) return null;
        URI uri = URI.create(value);
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !("https".equals(uri.getScheme()) || localHttp && "http".equals(uri.getScheme()))) {
            throw new IllegalArgumentException("S02 internal endpoint requires HTTPS; local HTTP must be explicit.");
        }
        if (!uri.getPath().endsWith(VALIDATE_PATH)) {
            throw new IllegalArgumentException("S02 validate endpoint path is not " + VALIDATE_PATH + ".");
        }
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

    private static SourceValidationUnavailableException unavailable() {
        return new SourceValidationUnavailableException();
    }
}
