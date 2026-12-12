package com.livingdocs.document;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"springdoc.api-docs.enabled=true", "spring.datasource.hikari.maximum-pool-size=3"})
class TemplatePatchApiIntegrationTest extends PostgresTestSupport {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @LocalServerPort
    int port;

    @Test
    void patchEnforcesEtagAppendsImmutableVersionAndGuardsTenantAndRetiredTemplates() throws Exception {
        UUID tenant = UUID.randomUUID(), otherTenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID lead = UUID.randomUUID(), dev = UUID.randomUUID();

        ReviewAuthorityTestServer.CONTEXTS.put(lead, ReviewAuthorityTestServer.context(lead, tenant, List.of(
                ReviewAuthorityTestServer.grant(workspace, List.of("TECHNICAL_LEAD"),
                        List.of("WORKSPACE_VIEW", "DOCUMENT_READ"), List.of()))));
        ReviewAuthorityTestServer.CONTEXTS.put(dev, ReviewAuthorityTestServer.context(dev, tenant, List.of(
                ReviewAuthorityTestServer.grant(workspace, List.of("DEVELOPER"),
                        List.of("WORKSPACE_VIEW", "DOCUMENT_READ"), List.of()))));

        String leadToken = DocumentCreateApiIntegrationTest.tokenFor(lead);
        String devToken = DocumentCreateApiIntegrationTest.tokenFor(dev);

        // Create workspace template via API-139
        String createBody = JSON.writeValueAsString(Map.of(
                "name", "Service Guide",
                "documentType", "MODULE_GUIDE",
                "sections", List.of(Map.of("key", "intro", "title", "Intro", "required", true, "order", 1)),
                "formattingRules", Map.of("headingStyle", "ATX")));
        var created = post(workspace, leadToken, createBody);
        assertThat(created.statusCode()).isEqualTo(201);
        UUID templateId = UUID.fromString(JSON.readTree(created.body()).at("/data/templateId").asString());
        String etagV1 = created.headers().firstValue("ETag").orElseThrow();

        String patchBody = JSON.writeValueAsString(Map.of(
                "name", "Service Guide v2",
                "sections", List.of(
                        Map.of("key", "intro", "title", "Intro", "required", true, "order", 1),
                        Map.of("key", "api", "title", "API", "required", false, "order", 2)),
                "formattingRules", Map.of("headingStyle", "ATX", "strictLinks", true)));

        // ETag preconditions & validation
        assertThat(patch(templateId, null, null, patchBody).statusCode()).isEqualTo(428);
        assertThat(patch(templateId, leadToken, null, patchBody).statusCode()).isEqualTo(428);
        assertThat(patch(templateId, leadToken, "W/\"bad\"", patchBody).statusCode()).isEqualTo(400);
        assertThat(patch(templateId, leadToken, "\"" + templateId + ":version-99\"", patchBody).statusCode())
                .isEqualTo(412);
        assertThat(patch(templateId, leadToken, etagV1, "{}").statusCode()).isEqualTo(400);
        assertThat(patch(templateId, devToken, etagV1, patchBody).statusCode()).isEqualTo(403);

        // Happy path: PATCH with matching If-Match -> 200 OK, ETag version-2, v1 preserved
        var updated = patch(templateId, leadToken, etagV1, patchBody);
        assertThat(updated.statusCode()).isEqualTo(200);
        assertThat(updated.headers().firstValue("ETag")).contains("\"" + templateId + ":version-2\"");
        var updatedData = JSON.readTree(updated.body()).at("/data");
        assertThat(updatedData.path("versionNo").asInt()).isEqualTo(2);
        assertThat(updatedData.path("name").asString()).isEqualTo("Service Guide v2");
        assertThat(updatedData.path("sections").size()).isEqualTo(2);

        // Old ETag is now stale (412)
        assertThat(patch(templateId, leadToken, etagV1, "{\"name\":\"Stale\"}").statusCode()).isEqualTo(412);

        // Verify v1 and v2 both exist in template_versions and v1 still has 1 section
        try (var c = admin(); var st = c.prepareStatement(
                "SELECT version_no, jsonb_array_length(sections) AS section_count FROM document.template_versions WHERE tenant_id=? AND template_id=? ORDER BY version_no")) {
            st.setObject(1, tenant);
            st.setObject(2, templateId);
            try (var rs = st.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt("version_no")).isEqualTo(1);
                assertThat(rs.getInt("section_count")).isEqualTo(1);
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt("version_no")).isEqualTo(2);
                assertThat(rs.getInt("section_count")).isEqualTo(2);
                assertThat(rs.next()).isFalse();
            }
        }

        // TENANT-scoped template edit -> 403; RETIRED template edit -> 409 TEMPLATE_RETIRED; other tenant -> 404
        UUID tenantTpl = seedTemplate(tenant, "TENANT", tenant, "Tenant Shared", "ACTIVE");
        UUID retiredTpl = seedTemplate(tenant, "WORKSPACE", workspace, "Retired Tpl", "RETIRED");
        UUID otherTenantTpl = seedTemplate(otherTenant, "WORKSPACE", UUID.randomUUID(), "Other Tenant", "ACTIVE");

        assertThat(patch(tenantTpl, leadToken, "\"" + tenantTpl + ":version-1\"", "{\"name\":\"Blocked\"}")
                .statusCode()).isEqualTo(403);
        var retiredResp = patch(retiredTpl, leadToken, "\"" + retiredTpl + ":version-1\"", "{\"name\":\"Blocked\"}");
        assertThat(retiredResp.statusCode()).isEqualTo(409);
        assertThat(JSON.readTree(retiredResp.body()).path("code").asString()).isEqualTo("TEMPLATE_RETIRED");
        assertThat(patch(otherTenantTpl, leadToken, "\"" + otherTenantTpl + ":version-1\"", "{\"name\":\"Hidden\"}")
                .statusCode()).isEqualTo(404);
    }

    private UUID seedTemplate(UUID tenantId, String scopeType, UUID scopeRef, String name, String status)
            throws Exception {
        UUID templateId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        try (var c = admin()) {
            try (var st = c.prepareStatement("""
                    INSERT INTO document.document_templates
                        (template_id, tenant_id, scope_type, scope_ref, name, document_type, status)
                    VALUES (?, ?, ?, ?, ?, 'ADR', ?)
                    """)) {
                st.setObject(1, templateId);
                st.setObject(2, tenantId);
                st.setString(3, scopeType);
                st.setObject(4, scopeRef);
                st.setString(5, name);
                st.setString(6, status);
                st.executeUpdate();
            }
            try (var st = c.prepareStatement("""
                    INSERT INTO document.template_versions
                        (template_version_id, tenant_id, template_id, version_no, structure_ref,
                         sections, placeholders, formatting_rules, published_at)
                    VALUES (?, ?, ?, 1, 'template://seed/v1', '[]'::jsonb, '[]'::jsonb, '{}'::jsonb, CURRENT_TIMESTAMP)
                    """)) {
                st.setObject(1, versionId);
                st.setObject(2, tenantId);
                st.setObject(3, templateId);
                st.executeUpdate();
            }
        }
        return templateId;
    }

    private HttpResponse<String> post(UUID workspaceId, String token, String body) throws Exception {
        var builder = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/v1/workspaces/" + workspaceId + "/templates"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> patch(UUID templateId, String token, String ifMatch, String body) throws Exception {
        var builder = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/v1/templates/" + templateId))
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(body));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (ifMatch != null) builder.header("If-Match", ifMatch);
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
