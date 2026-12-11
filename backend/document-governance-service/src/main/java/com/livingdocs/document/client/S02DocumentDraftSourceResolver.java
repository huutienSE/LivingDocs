package com.livingdocs.document.client;

import com.livingdocs.document.exception.DocumentDraftException;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.model.DraftSourceTargetKind;
import java.net.URI;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Calls API-069 with a service token scoped to the author-checked Document. */
@Component
public class S02DocumentDraftSourceResolver implements DocumentDraftSourceResolver {
    static final String RESOLVE_PATH = "/internal/v1/source/resolve";

    private final JsonMapper json;
    private final S01FreshAuthorizationClient authority;
    private final URI endpoint;
    private final Duration timeout;

    public S02DocumentDraftSourceResolver(JsonMapper json, S01FreshAuthorizationClient authority,
            @Value("${livingdocs.source-resolve.uri:}") String uri,
            @Value("${livingdocs.source-resolve.allow-insecure-http:false}") boolean localHttp,
            @Value("${livingdocs.source-resolve.timeout-ms:16000}") long timeoutMs) {
        this.json = json;
        this.authority = authority;
        this.endpoint = uri.isBlank() ? null : URI.create(uri);
        if (endpoint != null && (endpoint.getHost() == null || endpoint.getUserInfo() != null
                || endpoint.getQuery() != null || endpoint.getFragment() != null
                || !RESOLVE_PATH.equals(endpoint.getRawPath())
                || !("https".equals(endpoint.getScheme()) || localHttp && "http".equals(endpoint.getScheme())))) {
            throw new IllegalArgumentException("Configure the exact HTTPS API-069 endpoint or explicitly enable local HTTP.");
        }
        if (timeoutMs <= 0) {
            throw new IllegalArgumentException("Source resolve timeout must be positive.");
        }
        this.timeout = Duration.ofMillis(timeoutMs);
    }

    @Override
    public Snapshot resolve(Selection selection, String correlationId) {
        if (endpoint == null) {
            throw DocumentDraftException.sourceUnavailable();
        }
        try {
            String token = authority.issueSourceResolveToken(selection.scope(), correlationId);
            var body = json.createObjectNode()
                    .put("repositoryConnectionId", selection.scope().repositoryConnectionId().toString())
                    .put("targetKind", selection.targetKind().name())
                    .put("targetRef", selection.targetRef());
            if (selection.explicitSha() != null) body.put("explicitSha", selection.explicitSha());

            var response = InternalJsonHttp.post(endpoint, "Bearer " + token, null, json.writeValueAsString(body),
                    correlationId, timeout);
            int status = response.statusCode();
            if (status == 200 && InternalJsonHttp.hasMediaType(response, "application/json")) {
                var result = json.readTree(response.body());
                if ("SOURCE_RESOLVED".equals(result.path("code").asString()) && result.path("data").isObject()) {
                    return snapshot(result.path("data"));
                }
            }
            if ((status == 404 || status == 409) && InternalJsonHttp.hasMediaType(response, "application/problem+json")) {
                var problem = json.readTree(response.body());
                String code = problem.path("code").asString();
                if (status == 404 && "UNKNOWN_REF".equals(code)) {
                    throw new DocumentDraftException(ReviewErrorCode.SOURCE_TARGET_NOT_FOUND, "Source target not found.");
                }
                if (status == 409 && "STALE_SHA".equals(code)) {
                    throw DocumentDraftException.staleSha();
                }
            }
            throw DocumentDraftException.sourceUnavailable();
        } catch (DocumentDraftException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw DocumentDraftException.sourceUnavailable();
        } catch (ExecutionException | TimeoutException | RuntimeException ex) {
            throw DocumentDraftException.sourceUnavailable();
        }
    }

    private static Snapshot snapshot(JsonNode data) {
        var scope = new Scope(uuid(data.path("tenantId")), uuid(data.path("workspaceId")),
                uuid(data.path("repositoryConnectionId")));
        return new Snapshot(scope, DraftSourceTargetKind.valueOf(text(data.path("targetKind"))),
                text(data.path("targetRef")), text(data.path("resolvedSha")), text(data.path("configRevision")));
    }

    private static UUID uuid(JsonNode value) {
        String text = text(value);
        UUID id = UUID.fromString(text);
        if (!id.toString().equalsIgnoreCase(text)) throw DocumentDraftException.sourceUnavailable();
        return id;
    }

    private static String text(JsonNode value) {
        if (!value.isString() || value.asString().isBlank()) throw DocumentDraftException.sourceUnavailable();
        return value.asString();
    }
}
