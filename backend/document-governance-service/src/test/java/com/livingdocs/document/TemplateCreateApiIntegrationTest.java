package com.livingdocs.document;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"springdoc.api-docs.enabled=true", "spring.datasource.hikari.maximum-pool-size=3"})
class TemplateCreateApiIntegrationTest extends PostgresTestSupport {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @LocalServerPort
    int port;

    @Test
    void technicalLeadCreatesActiveWorkspaceTemplateWithV1AndAuditAndRejectsDuplicatesAndNonLead() throws Exception {
        UUID tenant = UUID.randomUUID(), workspace = UUID.randomUUID();
        UUID lead = UUID.randomUUID(), dev = UUID.randomUUID();

        ReviewAuthorityTestServer.CONTEXTS.put(lead, ReviewAuthorityTestServer.context(lead, tenant, List.of(
                ReviewAuthorityTestServer.grant(workspace, List.of("TECHNICAL_LEAD"),
                        List.of("WORKSPACE_VIEW", "DOCUMENT_READ"), List.of()))));
        ReviewAuthorityTestServer.CONTEXTS.put(dev, ReviewAuthorityTestServer.context(dev, tenant, List.of(
                ReviewAuthorityTestServer.grant(workspace, List.of("DEVELOPER"),
                        List.of("WORKSPACE_VIEW", "DOCUMENT_READ"), List.of()))));

        String leadToken = DocumentCreateApiIntegrationTest.tokenFor(lead);
        String devToken = DocumentCreateApiIntegrationTest.tokenFor(dev);

        String validPayload = JSON.writeValueAsString(Map.of(
                "name", "  API Reference Standard  ",
                "documentType", "API_REFERENCE",
                "sections", List.of(Map.of("key", "section-1", "title", "Overview", "required", true,
                        "description", "Use the verified HTTP route.", "order", 0)),
                "placeholders", List.of(Map.of("name", "endpoint", "codeEntityType", "CONTROLLER",
                        "bindingPath", "src/Controller.java", "required", true)),
                "formattingRules", Map.of("headingStyle", "ATX", "maxLineLength", 120)));

        // AuthN / AuthZ / Media-Type / Validation / 503
        assertThat(post(workspace, null, "application/json", validPayload).statusCode()).isEqualTo(401);
        assertThat(post(workspace, devToken, "application/json", validPayload).statusCode()).isEqualTo(403);
        assertThat(post(workspace, leadToken, "text/plain", validPayload).statusCode()).isEqualTo(415);
        assertThat(post(workspace, leadToken, "application/json", "{\"name\":\" \",\"documentType\":\"ADR\"}").statusCode())
                .isEqualTo(400);
        assertThat(post(workspace, leadToken, "application/json",
                "{\"name\":\"Valid\",\"documentType\":\"ADR\",\"unknownField\":true}").statusCode()).isEqualTo(400);

        assertThat(post(workspace, leadToken, "application/json",
                """
                {"name":"Legacy UI payload","content":"## Overview"}
                """).statusCode()).isEqualTo(400);

        ReviewAuthorityTestServer.STATUSES.put(lead, 503);
        assertThat(post(workspace, leadToken, "application/json", validPayload).statusCode()).isEqualTo(503);
        ReviewAuthorityTestServer.STATUSES.remove(lead);

        // Happy path: 201 Created + ETag + v1 + ACTIVE + audit
        var created = post(workspace, leadToken, "application/json", validPayload);
        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(created.headers().firstValue("Cache-Control")).contains("no-store");
        var data = JSON.readTree(created.body()).at("/data");
        UUID templateId = UUID.fromString(data.path("templateId").asString());
        assertThat(created.headers().firstValue("ETag")).contains("\"" + templateId + ":version-1\"");
        assertThat(data.path("status").asString()).isEqualTo("ACTIVE");
        assertThat(data.path("scopeType").asString()).isEqualTo("WORKSPACE");
        assertThat(data.path("versionNo").asInt()).isEqualTo(1);
        assertThat(data.path("sections").size()).isEqualTo(1);
        assertThat(data.path("placeholders").size()).isEqualTo(1);

        var detail = get("/api/v1/templates/" + templateId, leadToken);
        assertThat(detail.statusCode()).isEqualTo(200);
        var persisted = JSON.readTree(detail.body()).path("data");
        assertThat(persisted.path("documentType").asString()).isEqualTo("API_REFERENCE");
        assertThat(persisted.path("sections")).isEqualTo(data.path("sections"));
        assertThat(persisted.at("/sections/0/description").asString()).isEqualTo("Use the verified HTTP route.");

        var list = get("/api/v1/workspaces/" + workspace + "/templates", leadToken);
        assertThat(list.statusCode()).isEqualTo(200);
        var summary = JSON.readTree(list.body()).at("/data/items/0");
        assertThat(summary.path("templateId").asString()).isEqualTo(templateId.toString());
        assertThat(summary.path("documentType").asString()).isEqualTo("API_REFERENCE");

        // Case-insensitive trimmed duplicate name -> 409 TEMPLATE_NAME_CONFLICT
        String duplicatePayload = JSON.writeValueAsString(Map.of(
                "name", "api reference standard",
                "documentType", "API_REFERENCE"));
        var conflict = post(workspace, leadToken, "application/json", duplicatePayload);
        assertThat(conflict.statusCode()).isEqualTo(409);
        assertThat(JSON.readTree(conflict.body()).path("code").asString()).isEqualTo("TEMPLATE_NAME_CONFLICT");

        // Verify audit & RLS under ld_s04_app
        try (var c = admin(); var st = c.prepareStatement(
                "SELECT action, actor_identity_id, scope_type, scope_ref FROM document.template_audits WHERE tenant_id=? AND template_id=?")) {
            st.setObject(1, tenant);
            st.setObject(2, templateId);
            try (var rs = st.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("action")).isEqualTo("TEMPLATE_CREATED");
                assertThat(rs.getObject("actor_identity_id")).isEqualTo(lead);
                assertThat(rs.getString("scope_type")).isEqualTo("WORKSPACE");
                assertThat(rs.getObject("scope_ref")).isEqualTo(workspace);
            }
        }
        try (var c = java.sql.DriverManager.getConnection(databaseUrl(), "ld_s04_app", runtimePassword());
             var q = c.prepareStatement("SELECT count(*) FROM document.document_templates WHERE template_id=?")) {
            q.setObject(1, templateId);
            try (var rs = q.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1)).isZero();
            }
            try (var audit = c.createStatement()) {
                org.junit.jupiter.api.Assertions.assertThrows(SQLException.class,
                        () -> audit.executeQuery("SELECT * FROM document.template_audits"));
            }
        }
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + token)
                .GET().build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(UUID workspaceId, String token, String contentType, String body)
            throws Exception {
        var builder = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/v1/workspaces/" + workspaceId + "/templates"))
                .header("Content-Type", contentType)
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
