package com.livingdocs.document.client;

import com.livingdocs.document.client.DocumentDraftSourceResolver.Scope;
import com.livingdocs.document.exception.DocumentDraftException;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.model.DraftSourceTargetKind;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Calls S02 API-071 (mode=INSPECT_PATHS) with a workload:s04 token scoped to the document repository. */
@Component
public class S02DocumentSourcePathInspector implements DocumentSourcePathInspector {
    static final String CONTENT_PATH = "/internal/v1/source/content";

    private final JsonMapper json;
    private final S01FreshAuthorizationClient authority;
    private final URI endpoint;
    private final Duration timeout;

    public S02DocumentSourcePathInspector(
            JsonMapper json,
            S01FreshAuthorizationClient authority,
            @Value("${livingdocs.source-content.uri:}") String uri,
            @Value("${livingdocs.source-content.allow-insecure-http:false}") boolean localHttp,
            @Value("${livingdocs.source-content.timeout-ms:16000}") long timeoutMs) {
        this.json = json;
        this.authority = authority;
        this.endpoint = uri == null || uri.isBlank() ? null : URI.create(uri);
        if (endpoint != null && (endpoint.getHost() == null || endpoint.getUserInfo() != null
                || endpoint.getQuery() != null || endpoint.getFragment() != null
                || !CONTENT_PATH.equals(endpoint.getRawPath())
                || !("https".equals(endpoint.getScheme()) || localHttp && "http".equals(endpoint.getScheme())))) {
            throw new IllegalArgumentException("Configure the exact HTTPS API-071 endpoint or explicitly enable local HTTP.");
        }
        if (timeoutMs <= 0) {
            throw new IllegalArgumentException("Source content timeout must be positive.");
        }
        this.timeout = Duration.ofMillis(timeoutMs);
    }

    @Override
    public boolean isConfigured() {
        return endpoint != null;
    }

    @Override
    public List<InspectedPath> inspect(
            Scope scope,
            DraftSourceTargetKind targetKind,
            String targetRef,
            String headSha,
            List<String> paths,
            String correlationId) {
        if (endpoint == null) {
            throw DocumentDraftException.sourceUnavailable();
        }
        if (scope == null || targetKind == null || targetRef == null || headSha == null || paths == null || paths.isEmpty()) {
            throw new DocumentDraftException(ReviewErrorCode.INVALID_REQUEST, "Source inspection parameters are invalid.");
        }
        try {
            String token = authority.issueSourceContentToken(scope, correlationId);
            var body = json.createObjectNode()
                    .put("repositoryConnectionId", scope.repositoryConnectionId().toString())
                    .put("targetKind", targetKind.name())
                    .put("targetRef", targetRef)
                    .put("headSha", headSha)
                    .put("mode", "INSPECT_PATHS");
            var pathArray = body.putArray("paths");
            paths.forEach(pathArray::add);

            var response = InternalJsonHttp.post(endpoint, "Bearer " + token, null, json.writeValueAsString(body),
                    correlationId, timeout);
            int status = response.statusCode();
            if (status == 200 && InternalJsonHttp.hasMediaType(response, "application/json")) {
                var result = json.readTree(response.body());
                JsonNode inspected = result.path("data").path("inspectedPaths");
                if ("SOURCE_CONTENT_READ".equals(result.path("code").asString()) && inspected.isArray()) {
                    List<InspectedPath> out = new ArrayList<>();
                    for (JsonNode entry : inspected) {
                        String path = requiredText(entry.path("path"));
                        String availability = requiredText(entry.path("availability"));
                        JsonNode blobNode = entry.path("blobSha");
                        String blobSha = blobNode.isString() && !blobNode.asString().isBlank() ? blobNode.asString() : null;
                        JsonNode sizeNode = entry.path("byteSize");
                        Long byteSize = sizeNode.isIntegralNumber() ? sizeNode.asLong() : null;
                        out.add(new InspectedPath(path, availability, blobSha, byteSize));
                    }
                    return List.copyOf(out);
                }
            }
            if (status == 404 && InternalJsonHttp.hasMediaType(response, "application/problem+json")) {
                var problem = json.readTree(response.body());
                if ("UNKNOWN_REF".equals(problem.path("code").asString())) {
                    throw new DocumentDraftException(ReviewErrorCode.SOURCE_TARGET_NOT_FOUND, "Source target not found.");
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

    private static String requiredText(JsonNode node) {
        if (!node.isString() || node.asString().isBlank()) {
            throw DocumentDraftException.sourceUnavailable();
        }
        return node.asString();
    }
}
