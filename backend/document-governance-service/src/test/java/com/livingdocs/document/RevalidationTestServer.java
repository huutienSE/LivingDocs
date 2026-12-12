package com.livingdocs.document;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static com.livingdocs.document.ManagerDecisionApiIntegrationTest.SHA_B;

/** Loopback API-069/API-097, consuming the scoped token issued by the S01 test authority. */
final class RevalidationTestServer implements AutoCloseable {
    private final HttpServer server;
    private final JsonMapper json = new JsonMapper();
    final Map<UUID, String> heads = new ConcurrentHashMap<>();
    final Map<UUID, String> responses = new ConcurrentHashMap<>();
    final Map<UUID, JsonNode> requests = new ConcurrentHashMap<>();

    RevalidationTestServer() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/internal/v1/source/resolve", this::handle);
            server.createContext("/internal/v1/revalidation/impact", this::handle);
            server.start();
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }

    String uri(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var body = json.readTree(exchange.getRequestBody().readAllBytes());
            var token = exchange.getRequestHeaders().getFirst("Authorization").substring(7);
            var issued = ReviewAuthorityTestServer.ASSERTIONS.get(token);
            String path = exchange.getRequestURI().getPath();
            boolean resolve = path.endsWith("/resolve");
            String audience = resolve ? "livingdocs-s02-internal" : "livingdocs-s03-internal";
            String operation = resolve ? "source:resolve" : "revalidation:impact";
            if (issued == null || !path.equals(issued.path("path").asString())
                    || !operation.equals(issued.path("operation").asString())
                    || !audience.equals(issued.path("audience").asString())
                    || issued.has("action") || issued.has("actorTokenSha256")
                    || !"POST".equals(issued.path("method").asString())
                    || !issued.path("repositoryConnectionId").equals(body.path("repositoryConnectionId"))) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            var repo = UUID.fromString(body.path("repositoryConnectionId").asString());
            if (resolve) {
                reply(exchange, "SOURCE_RESOLVED", Map.of("tenantId", issued.path("tenantId"),
                        "workspaceId", issued.path("workspaceId"), "repositoryConnectionId", repo,
                        "targetKind", body.path("targetKind"), "targetRef", body.path("targetRef"),
                        "resolvedSha", heads.getOrDefault(repo, SHA_B), "configRevision", "cfg-1"));
                return;
            }
            if (!issued.path("tenantId").equals(body.path("tenantId"))
                    || !issued.path("workspaceId").equals(body.path("workspaceId"))
                    || !body.path("correlationId").asString().equals(exchange.getRequestHeaders().getFirst("X-Correlation-ID"))) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            requests.put(repo, body);
            String mode = responses.getOrDefault(repo, "NO_RELEVANT_IMPACT");
            if ("DOWN".equals(mode)) {
                exchange.sendResponseHeaders(503, -1);
                return;
            }
            String evidence = switch (mode) {
                case "PARTIAL", "REJECTED" -> mode;
                default -> "VERIFIED";
            };
            String outcome = switch (mode) {
                case "RELEVANT_IMPACT", "INCONCLUSIVE" -> mode;
                default -> "NO_RELEVANT_IMPACT";
            };
            reply(exchange, "REVALIDATION_IMPACT_EVALUATED", Map.of("outcome", outcome, "reasonCode", "TEST",
                    "evidenceStatus", evidence, "evidenceRefs", java.util.List.of(),
                    "evaluatedHeadSha", "WRONG_HEAD".equals(mode) ? "f".repeat(40) : body.path("currentHeadSha").asString()));
        }
    }

    private void reply(HttpExchange exchange, String code, Object data) throws IOException {
        byte[] payload = json.writeValueAsBytes(Map.of("code", code, "message", "test", "data", data));
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, payload.length);
        exchange.getResponseBody().write(payload);
    }

    @Override public void close() { server.stop(0); }
}
