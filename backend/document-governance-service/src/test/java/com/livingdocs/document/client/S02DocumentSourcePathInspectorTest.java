package com.livingdocs.document.client;

import com.livingdocs.document.client.DocumentDraftSourceResolver.Scope;
import com.livingdocs.document.exception.DocumentDraftException;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.model.DraftSourceTargetKind;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class S02DocumentSourcePathInspectorTest {
    private static final String SHA = "a".repeat(40);
    private static final String BLOB = "b".repeat(40);
    private static final JsonMapper JSON = new JsonMapper();

    @Test
    void missingEndpointReturnsSourceUnavailableBeforeRequestingToken() {
        var authority = mock(S01FreshAuthorizationClient.class);
        var inspector = new S02DocumentSourcePathInspector(JSON, authority, "", false, 16000);
        assertThat(inspector.isConfigured()).isFalse();
        var scope = new Scope(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());

        assertThatThrownBy(() -> inspector.inspect(scope, DraftSourceTargetKind.TRACKED_BRANCH,
                "refs/heads/main", SHA, List.of("src/App.java"), "corr-1"))
                .isInstanceOfSatisfying(DocumentDraftException.class, failure -> {
                    assertThat(failure.getErrorCode()).isEqualTo(ReviewErrorCode.SOURCE_RESOLVE_UNAVAILABLE);
                    assertThat(failure.status()).isEqualTo(503);
                });
        verifyNoInteractions(authority);
    }

    @Test
    void rejectsInsecureHttpUnlessExplicitlyEnabledAndWrongPath() {
        var authority = mock(S01FreshAuthorizationClient.class);
        assertThatThrownBy(() -> new S02DocumentSourcePathInspector(
                JSON, authority, "http://127.0.0.1:8082/internal/v1/source/content", false, 1000))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new S02DocumentSourcePathInspector(
                JSON, authority, "https://s02.internal/internal/v1/source/resolve", false, 1000))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void callsInspectPathsContractAndHandlesFailures() throws Exception {
        var capturedBody = new AtomicReference<JsonNode>();
        var status = new AtomicInteger(200);
        var responseJson = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/v1/source/content", exchange -> {
            try (exchange) {
                capturedBody.set(JSON.readTree(exchange.getRequestBody().readAllBytes()));
                byte[] bytes = responseJson.get().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type",
                        status.get() == 200 ? "application/json" : "application/problem+json");
                exchange.sendResponseHeaders(status.get(), bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            var scope = new Scope(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
            var authority = mock(S01FreshAuthorizationClient.class);
            when(authority.issueSourceContentToken(scope, "corr-inspect")).thenReturn("s04-content-token");
            var inspector = new S02DocumentSourcePathInspector(
                    JSON, authority, "http://127.0.0.1:" + server.getAddress().getPort() + "/internal/v1/source/content",
                    true, 3000);
            assertThat(inspector.isConfigured()).isTrue();

            responseJson.set(JSON.writeValueAsString(Map.of(
                    "code", "SOURCE_CONTENT_READ",
                    "data", Map.of("inspectedPaths", List.of(
                            Map.of("path", "src/App.java", "availability", "AVAILABLE", "blobSha", BLOB, "byteSize", 90))))));
            var result = inspector.inspect(scope, DraftSourceTargetKind.TRACKED_BRANCH,
                    "refs/heads/main", SHA, List.of("src/App.java"), "corr-inspect");
            assertThat(result).hasSize(1);
            assertThat(result.getFirst().availability()).isEqualTo("AVAILABLE");
            assertThat(result.getFirst().blobSha()).isEqualTo(BLOB);
            assertThat(capturedBody.get().path("mode").asString()).isEqualTo("INSPECT_PATHS");
            assertThat(capturedBody.get().path("headSha").asString()).isEqualTo(SHA);
            assertThat(capturedBody.get().at("/paths/0").asString()).isEqualTo("src/App.java");

            status.set(404);
            responseJson.set(JSON.writeValueAsString(Map.of("code", "UNKNOWN_REF")));
            assertThatThrownBy(() -> inspector.inspect(scope, DraftSourceTargetKind.TRACKED_BRANCH,
                    "refs/heads/main", SHA, List.of("src/App.java"), "corr-inspect"))
                    .isInstanceOfSatisfying(DocumentDraftException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ReviewErrorCode.SOURCE_TARGET_NOT_FOUND));

            status.set(503);
            responseJson.set(JSON.writeValueAsString(Map.of("code", "SOURCE_UNAVAILABLE")));
            assertThatThrownBy(() -> inspector.inspect(scope, DraftSourceTargetKind.TRACKED_BRANCH,
                    "refs/heads/main", SHA, List.of("src/App.java"), "corr-inspect"))
                    .isInstanceOfSatisfying(DocumentDraftException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ReviewErrorCode.SOURCE_RESOLVE_UNAVAILABLE));
        } finally {
            server.stop(0);
        }
    }
}
