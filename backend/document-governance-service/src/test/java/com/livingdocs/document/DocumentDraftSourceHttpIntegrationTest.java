package com.livingdocs.document;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static com.livingdocs.document.ReviewApiIntegrationTest.fixture;
import static com.livingdocs.document.ReviewApiIntegrationTest.scalar;
import static com.livingdocs.document.ReviewCommentsApiIntegrationTest.grant;
import static com.livingdocs.document.ReviewCommentsApiIntegrationTest.tokenFor;
import static org.assertj.core.api.Assertions.assertThat;

/** Runs S04 and its real resolver against controlled HTTP receivers and PostgreSQL. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "spring.config.import=")
class DocumentDraftSourceHttpIntegrationTest extends PostgresTestSupport {
    private static final String PATH = "/internal/v1/source/resolve";
    private static final String CORRELATION_ID = "liv164-source-http";
    private static final String SHA = "a".repeat(40);
    private static final JsonMapper JSON = new JsonMapper();
    private static final Map<UUID, SourceFixture> SOURCES = new ConcurrentHashMap<>();
    private static final HttpServer SOURCE = startSource();

    @LocalServerPort int port;
    private final HttpClient http = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void sourceEndpoint(DynamicPropertyRegistry properties) {
        properties.add("livingdocs.source-resolve.uri", () -> "http://127.0.0.1:" + SOURCE.getAddress().getPort() + PATH);
        properties.add("livingdocs.source-resolve.allow-insecure-http", () -> true);
        properties.add("livingdocs.submit.access-context-uri", ReviewAuthorityTestServer::uri);
        properties.add("livingdocs.submit.allow-insecure-http", () -> true);
    }

    @AfterAll static void stopSource() {
        SOURCE.stop(0);
    }

    @Test void persistsSnapshotFromScopedHttpResolveAndReplaysWithoutResolvingAgain() throws Exception {
        var source = author();
        var author = source.author;
        String token = tokenFor(author);
        String createPath = "/api/v1/documents/" + author.document() + "/versions";
        String body = """
                {"content":"Manual draft","targetKind":"PR","targetRef":"7","explicitSha":"%s","sourceRelationship":"CODE_RELATED"}
                """.formatted(SHA);
        var created = send("POST", createPath, token, body, Map.of("Idempotency-Key", "resolve"));
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        var draft = JSON.readTree(created.body()).path("data");
        String versionId = draft.path("versionId").asString();
        assertThat(draft.path("sourceSha").asString()).isEqualTo(SHA);
        assertThat(source.calls.get()).isEqualTo(1);
        var wire = source.received.get();
        assertThat(wire.freshAuthorChecks()).isEqualTo(1);
        assertThat(wire.correlationId()).isEqualTo(CORRELATION_ID);
        assertThat(wire.request()).isEqualTo(JSON.valueToTree(Map.of(
                "repositoryConnectionId", author.repository().toString(), "targetKind", "PR", "targetRef", "7",
                "explicitSha", SHA)));
        assertThat(wire.issuance()).isEqualTo(JSON.valueToTree(Map.of(
                "audience", "livingdocs-s02-internal", "operation", "source:resolve", "method", "POST", "path", PATH,
                "tenantId", author.tenant().toString(), "workspaceId", author.workspace().toString(),
                "repositoryConnectionId", author.repository().toString())));

        String versionPath = created.headers().firstValue("Location").orElseThrow();
        UUID version = UUID.fromString(versionId);
        var detail = send("GET", versionPath, token, null, Map.of());
        assertThat(detail.statusCode()).isEqualTo(200);
        var binding = JSON.readTree(detail.body()).path("data");
        assertThat(binding.path("sourceTargetKind").asString()).isEqualTo("PR");
        assertThat(binding.path("sourceTargetRef").asString()).isEqualTo("7");
        assertThat(binding.path("sourceConfigRevision").asString()).isEqualTo("source-http-revision");
        assertThat(binding.path("sourceCapturedAt").asString()).isNotBlank();
        assertThat(scalar("SELECT source_ref FROM document.document_evidence_refs WHERE document_version_id = ?", version))
                .isEqualTo("urn:livingdocs:s04:repository-connection:" + author.repository() + ":source:PR:7:commit:" + SHA);

        source.reply.set(new Reply(503, "SOURCE_UNAVAILABLE", false));
        var replay = send("POST", createPath, token, body, Map.of("Idempotency-Key", "resolve"));
        assertThat(replay.statusCode()).isEqualTo(201);
        assertThat(replay.body()).isEqualTo(created.body());
        assertThat(source.calls.get()).isEqualTo(1);

        String etag = detail.headers().firstValue("ETag").orElseThrow();
        var submitted = send("POST", versionPath + "/submit", token, "{}",
                Map.of("Idempotency-Key", "submit", "If-Match", etag));
        assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(200);
        assertThat(JSON.readTree(submitted.body()).at("/data/sourceBinding/headSha").asString()).isEqualTo(SHA);
    }

    @Test void mapsResolveFailuresAndRejectsSnapshotFromAnotherScopeWithoutWritingDraft() throws Exception {
        var source = author();
        var author = source.author;
        String token = tokenFor(author);
        String path = "/api/v1/documents/" + author.document() + "/versions";
        String body = """
                {"content":"Manual draft","targetKind":"TRACKED_BRANCH","targetRef":"refs/heads/main","sourceRelationship":"CODE_RELATED"}
                """;
        for (var failure : List.of(
                new Failure(new Reply(404, "UNKNOWN_REF", false), 404, "SOURCE_TARGET_NOT_FOUND"),
                new Failure(new Reply(409, "STALE_SHA", false), 409, "STALE_SHA"),
                new Failure(new Reply(401, "INVALID_SERVICE_IDENTITY", false), 503, "SOURCE_RESOLVE_UNAVAILABLE"),
                new Failure(new Reply(503, "SOURCE_UNAVAILABLE", false), 503, "SOURCE_RESOLVE_UNAVAILABLE"),
                new Failure(new Reply(200, "SOURCE_RESOLVED", true), 503, "SOURCE_RESOLVE_UNAVAILABLE"))) {
            source.reply.set(failure.upstream());
            var response = send("POST", path, token, body, Map.of("Idempotency-Key", "retry"));
            assertThat(response.statusCode()).as(response.body()).isEqualTo(failure.status());
            assertThat(JSON.readTree(response.body()).path("code").asString()).isEqualTo(failure.code());
            assertThat(response.body()).doesNotContain("test upstream detail");
        }
        assertThat(source.received.get().request().has("explicitSha")).isFalse();
        assertThat(scalar("SELECT count(*) FROM document.document_versions WHERE document_id = ?", author.document()))
                .isEqualTo(1L);
        assertThat(scalar("SELECT count(*) FROM document.document_draft_receipts WHERE document_id = ?", author.document()))
                .isEqualTo(0L);
        source.reply.set(new Reply(200, "SOURCE_RESOLVED", false));
        assertThat(send("POST", path, token, body, Map.of("Idempotency-Key", "retry")).statusCode()).isEqualTo(201);
    }

    private static SourceFixture author() throws Exception {
        var author = fixture();
        grant(author, author.tenant(), author.workspace(), List.of("DEVELOPER"),
                List.of("WORKSPACE_VIEW", "DOCUMENT_READ", "DOCUMENT_AUTHOR"), List.of(author.repository()));
        var source = new SourceFixture(author);
        SOURCES.put(author.repository(), source);
        return source;
    }

    private HttpResponse<String> send(String method, String path, String token, String body, Map<String, String> headers)
            throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(20)).header("Authorization", "Bearer " + token)
                .header("X-Correlation-ID", CORRELATION_ID);
        headers.forEach(builder::header);
        if (body != null) builder.header("Content-Type", "application/json");
        return http.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpServer startSource() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(PATH, DocumentDraftSourceHttpIntegrationTest::resolve);
            server.start();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> server.stop(0)));
            return server;
        } catch (IOException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    private static void resolve(HttpExchange exchange) throws IOException {
        try (exchange) {
            var body = JSON.readTree(exchange.getRequestBody().readAllBytes());
            UUID repository = UUID.fromString(body.path("repositoryConnectionId").asString());
            var source = SOURCES.get(repository);
            var headers = exchange.getRequestHeaders();
            String bearer = headers.getFirst("Authorization");
            JsonNode issuance = bearer != null && bearer.startsWith("Bearer ")
                    ? ReviewAuthorityTestServer.ASSERTIONS.get(bearer.substring(7)) : null;
            if (source == null || issuance == null || !"POST".equals(exchange.getRequestMethod())
                    || headers.getFirst("X-LD-Service-Assertion") != null
                    || !"source:resolve".equals(issuance.path("operation").asString())
                    || !body.path("repositoryConnectionId").equals(issuance.path("repositoryConnectionId"))) {
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            var author = source.author;
            source.calls.incrementAndGet();
            source.received.set(new WireRequest(body, issuance, headers.getFirst("X-Correlation-ID"),
                    ReviewAuthorityTestServer.FRESH_CALLS.getOrDefault(author.actor(), 0)));
            var reply = source.reply.get();
            if (reply.status() != 200) {
                respond(exchange, reply.status(), "application/problem+json",
                        Map.of("code", reply.code(), "detail", "test upstream detail"));
                return;
            }
            respond(exchange, 200, "application/json", Map.of("code", reply.code(), "data", Map.of(
                    "tenantId", author.tenant(), "workspaceId", author.workspace(),
                    "repositoryConnectionId", reply.wrongScope() ? UUID.randomUUID() : repository,
                    "targetKind", body.path("targetKind"), "targetRef", body.path("targetRef"),
                    "resolvedSha", SHA, "configRevision", "source-http-revision")));
        }
    }

    private static void respond(HttpExchange exchange, int status, String contentType, Object response) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(response);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private record WireRequest(JsonNode request, JsonNode issuance, String correlationId, int freshAuthorChecks) {}
    private record Reply(int status, String code, boolean wrongScope) {}
    private record Failure(Reply upstream, int status, String code) {}

    private static final class SourceFixture {
        private final ReviewApiIntegrationTest.Fixture author;
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicReference<WireRequest> received = new AtomicReference<>();
        private final AtomicReference<Reply> reply = new AtomicReference<>(new Reply(200, "SOURCE_RESOLVED", false));

        private SourceFixture(ReviewApiIntegrationTest.Fixture author) {
            this.author = author;
        }
    }
}
