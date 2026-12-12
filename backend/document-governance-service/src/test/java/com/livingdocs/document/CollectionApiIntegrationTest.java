package com.livingdocs.document;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"springdoc.api-docs.enabled=true", "spring.datasource.hikari.maximum-pool-size=3"})
class CollectionApiIntegrationTest extends PostgresTestSupport {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @LocalServerPort
    int port;

    @Test
    void activeMembershipCanListAndFreshAuthorizationControlsCreation() throws Exception {
        UUID tenant = UUID.randomUUID(), workspace = UUID.randomUUID(), actor = UUID.randomUUID();
        UUID reader = UUID.randomUUID(), outsider = UUID.randomUUID();
        member(actor, tenant, workspace);
        member(reader, tenant, workspace);
        member(outsider, UUID.randomUUID(), UUID.randomUUID());
        String leadToken = DocumentCreateApiIntegrationTest.tokenFor(actor);
        String readerToken = DocumentCreateApiIntegrationTest.tokenFor(reader);
        String outsiderToken = DocumentCreateApiIntegrationTest.tokenFor(outsider);
        ReviewAuthorityTestServer.FRESH_DECISIONS.put(reader, "DENY");

        assertThat(get(workspace, null, "").statusCode()).isEqualTo(401);
        assertThat(get(workspace, outsiderToken, "").statusCode()).isEqualTo(403);
        assertThat(get(workspace, readerToken, "?size=101").statusCode()).isEqualTo(400);
        assertThat(post(workspace, readerToken, "{\"name\":\"Denied\"}").statusCode()).isEqualTo(403);
        assertThat(post(workspace, leadToken, "{\"name\":null}").statusCode()).isEqualTo(400);
        assertThat(post(workspace, leadToken, "{\"name\":\"  \"}").statusCode()).isEqualTo(400);
        assertThat(post(workspace, leadToken, "{\"name\":\"Valid\",\"tenantId\":\"forged\"}").statusCode()).isEqualTo(400);
        ReviewAuthorityTestServer.FRESH_STATUSES.put(actor, 503);
        assertThat(post(workspace, leadToken, "{\"name\":\"Unavailable\"}").statusCode()).isEqualTo(503);
        ReviewAuthorityTestServer.FRESH_STATUSES.remove(actor);

        var first = postAsync(workspace, leadToken, "{\"name\":\"  LivingDocs  \"}");
        var second = postAsync(workspace, leadToken, "{\"name\":\"livingdocs\"}");
        var results = List.of(first.join(), second.join());
        assertThat(results).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(201, 409);
        var created = results.stream().filter(r -> r.statusCode() == 201).findFirst().orElseThrow();
        var id = UUID.fromString(JSON.readTree(created.body()).at("/data/collectionId").asString());
        assertThat(created.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(created.headers().firstValue("X-Correlation-ID")).isPresent();
        var page = get(workspace, readerToken, "?page=0&size=1");
        assertThat(page.statusCode()).isEqualTo(200);
        var body = JSON.readTree(page.body());
        assertThat(body.at("/data/totalElements").asInt()).isEqualTo(1);
        assertThat(body.at("/data/items/0/collectionId").asString()).isEqualTo(id.toString());
        assertThat(get(workspace, readerToken, "?page=1&size=1").statusCode()).isEqualTo(200);
        try (var c = admin(); var statement = c.prepareStatement("""
                SELECT actor_identity_id, workspace_id, correlation_id, decision_id, authz_revision
                FROM document.collection_audits WHERE tenant_id=? AND collection_id=?
                """)) {
            statement.setObject(1, tenant);
            statement.setObject(2, id);
            try (var rows = statement.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getObject("actor_identity_id")).isEqualTo(actor);
                assertThat(rows.getObject("workspace_id")).isEqualTo(workspace);
                assertThat(rows.getString("correlation_id")).isEqualTo(created.headers().firstValue("X-Correlation-ID").orElseThrow());
                assertThat(rows.getObject("decision_id")).isNotNull();
                assertThat(rows.getLong("authz_revision")).isEqualTo(2);
                assertThat(rows.next()).isFalse();
            }
        }

        ReviewAuthorityTestServer.FRESH_DECISIONS.put(actor, "DENY");
        assertThat(post(workspace, leadToken, "{\"name\":\"Revoked\"}").statusCode()).isEqualTo(403);
        assertThat(get(workspace, leadToken, "").statusCode()).isEqualTo(200);
        try (var c = java.sql.DriverManager.getConnection(databaseUrl(), "ld_s04_app", runtimePassword());
             var query = c.prepareStatement("SELECT count(*) FROM document.document_collections WHERE collection_id=?")) {
            query.setObject(1, id);
            try (var rows = query.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getInt(1)).isZero();
            }
            try (var audit = c.createStatement()) {
                org.junit.jupiter.api.Assertions.assertThrows(SQLException.class,
                        () -> audit.executeQuery("SELECT * FROM document.collection_audits"));
            }
        }
    }

    @Test
    void auditConstraintFailureRollsBackCollectionCreation() throws Exception {
        UUID tenant = UUID.randomUUID(), workspace = UUID.randomUUID(), actor = UUID.randomUUID();
        String marker = "Audit fault " + UUID.randomUUID();
        member(actor, tenant, workspace);
        String token = DocumentCreateApiIntegrationTest.tokenFor(actor);

        try (var c = admin(); var statement = c.createStatement()) {
            statement.execute("""
                    CREATE FUNCTION document.reject_collection_audit_test() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        IF NEW.correlation_id = 'liv195-audit-fault' THEN
                            RAISE EXCEPTION 'Collection audit test fault';
                        END IF;
                        RETURN NEW;
                    END;
                    $$;
                    """);
            statement.execute("""
                    CREATE TRIGGER reject_collection_audit_test
                    BEFORE INSERT ON document.collection_audits
                    FOR EACH ROW EXECUTE FUNCTION document.reject_collection_audit_test();
                    """);
        }
        try {
            var post = request(workspace, token, "").header("Content-Type", "application/json")
                    .header("X-Correlation-ID", "liv195-audit-fault")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(java.util.Map.of("name", marker)))).build();
            var result = HTTP.send(post, HttpResponse.BodyHandlers.ofString());
            assertThat(result.statusCode()).isEqualTo(500);
            assertThat(JSON.readTree(result.body()).path("code").asString()).isEqualTo("PERSISTENCE_ERROR");
            var page = get(workspace, token, "");
            assertThat(page.statusCode()).isEqualTo(200);
            assertThat(JSON.readTree(page.body()).at("/data/totalElements").asInt()).isZero();
        } finally {
            try (var c = admin(); var statement = c.createStatement()) {
                statement.execute("DROP TRIGGER reject_collection_audit_test ON document.collection_audits");
                statement.execute("DROP FUNCTION document.reject_collection_audit_test()");
            }
        }
    }

    @Test
    void openApiDescribesTheImplementedOperations() throws Exception {
        UUID actor = UUID.randomUUID();
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v3/api-docs"))
                .header("Authorization", "Bearer " + DocumentCreateApiIntegrationTest.tokenFor(actor)).GET().build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode operations = JSON.readTree(response.body()).path("paths")
                .path("/api/v1/workspaces/{workspaceId}/collections");
        assertThat(operations.path("get").path("operationId").asString()).isEqualTo("api131_get");
        assertThat(operations.path("post").path("operationId").asString()).isEqualTo("api132_post");
        assertThat(operations.path("post").path("responses").has("409")).isTrue();
    }

    private void member(UUID actor, UUID tenant, UUID workspace) {
        var context = ReviewAuthorityTestServer.context(actor, tenant, List.of());
        context.put("activeWorkspaceIds", List.of(workspace));
        ReviewAuthorityTestServer.CONTEXTS.put(actor, context);
    }

    private HttpResponse<String> get(UUID workspace, String token, String query) throws Exception {
        return HTTP.send(request(workspace, token, query).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(UUID workspace, String token, String payload) {
        return postAsync(workspace, token, payload).join();
    }

    private java.util.concurrent.CompletableFuture<HttpResponse<String>> postAsync(
            UUID workspace, String token, String payload) {
        return HTTP.sendAsync(request(workspace, token, "").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(UUID workspace, String token, String query) {
        var builder = HttpRequest.newBuilder(URI.create(
                "http://127.0.0.1:" + port + "/api/v1/workspaces/" + workspace + "/collections" + query));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return builder;
    }
}
