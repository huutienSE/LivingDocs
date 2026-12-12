package com.livingdocs.document;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"springdoc.api-docs.enabled=true", "spring.datasource.hikari.maximum-pool-size=1"})
class TemplateReadApiIntegrationTest extends PostgresTestSupport {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @LocalServerPort
    int port;

    @Test
    void listsWorkspaceAndTenantActiveTemplatesWithKindFilterPaginationAndReadOnlyInvariant() throws Exception {
        UUID tenant = UUID.randomUUID(), otherTenant = UUID.randomUUID();
        UUID workspaceA = UUID.randomUUID(), workspaceB = UUID.randomUUID(), emptyWs = UUID.randomUUID();
        UUID reader = UUID.randomUUID(), noReadPerm = UUID.randomUUID();

        ReviewAuthorityTestServer.CONTEXTS.put(reader, ReviewAuthorityTestServer.context(reader, tenant, List.of(
                ReviewAuthorityTestServer.grant(workspaceA, List.of("DEVELOPER"),
                        List.of("WORKSPACE_VIEW", "DOCUMENT_READ"), List.of()),
                ReviewAuthorityTestServer.grant(emptyWs, List.of("STAFF"),
                        List.of("WORKSPACE_VIEW", "DOCUMENT_READ"), List.of()))));
        ReviewAuthorityTestServer.CONTEXTS.put(noReadPerm, ReviewAuthorityTestServer.context(noReadPerm, tenant, List.of(
                ReviewAuthorityTestServer.grant(workspaceA, List.of("DEVELOPER"),
                        List.of("WORKSPACE_VIEW"), List.of()))));

        UUID wsActive1 = seedTemplate(tenant, "WORKSPACE", workspaceA, "API Guide", "API_REFERENCE", "ACTIVE", 1);
        UUID wsActive2 = seedTemplate(tenant, "WORKSPACE", workspaceA, "ADR Base", "ADR", "ACTIVE", 2);
        UUID tenantShared = seedTemplate(tenant, "TENANT", tenant, "Global README", "README", "ACTIVE", 1);
        seedTemplate(tenant, "WORKSPACE", workspaceA, "Old Retired", "API_REFERENCE", "RETIRED", 1);
        UUID otherWsTpl = seedTemplate(tenant, "WORKSPACE", workspaceB, "Workspace B Only", "ADR", "ACTIVE", 1);
        UUID otherTenantTpl = seedTemplate(otherTenant, "TENANT", otherTenant, "Other Tenant", "ADR", "ACTIVE", 1);

        String readerToken = DocumentCreateApiIntegrationTest.tokenFor(reader);
        String noPermToken = DocumentCreateApiIntegrationTest.tokenFor(noReadPerm);

        // AuthN / AuthZ / 503 / 400
        assertProblem(get("/api/v1/workspaces/" + workspaceA + "/templates", null), 401, "UNAUTHENTICATED");
        assertProblem(get("/api/v1/workspaces/" + workspaceA + "/templates", noPermToken), 403, "TEMPLATE_FORBIDDEN");
        assertProblem(get("/api/v1/workspaces/" + workspaceA + "/templates?size=101", readerToken), 400, "INVALID_REQUEST");
        assertProblem(get("/api/v1/workspaces/" + workspaceA + "/templates?unknown=1", readerToken), 400, "INVALID_REQUEST");
        assertProblem(get("/api/v1/workspaces/" + workspaceA + "/templates?page=0&page=1", readerToken), 400, "INVALID_REQUEST");
        assertProblem(get("/api/v1/workspaces/" + workspaceA + "/templates?page=2147483647&size=100", readerToken), 400, "INVALID_REQUEST");

        ReviewAuthorityTestServer.STATUSES.put(reader, 503);
        try {
            assertProblem(get("/api/v1/workspaces/" + workspaceA + "/templates", readerToken), 503, "AUTHORIZATION_UNAVAILABLE");
        } finally {
            ReviewAuthorityTestServer.STATUSES.remove(reader);
        }

        // API-138: lists WORKSPACE + TENANT active templates, excludes RETIRED and other workspace/tenant
        var page0 = get("/api/v1/workspaces/" + workspaceA + "/templates?page=0&size=2", readerToken);
        assertThat(page0.statusCode()).isEqualTo(200);
        assertThat(page0.headers().firstValue("Cache-Control")).contains("no-store");
        var body0 = JSON.readTree(page0.body());
        assertThat(body0.at("/data/totalElements").asInt()).isEqualTo(3);
        assertThat(body0.at("/data/items").size()).isEqualTo(2);

        var page1 = get("/api/v1/workspaces/" + workspaceA + "/templates?page=1&size=2", readerToken);
        assertThat(page1.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(page1.body()).at("/data/items").size()).isEqualTo(1);

        // Filter by kind
        var filtered = get("/api/v1/workspaces/" + workspaceA + "/templates?kind=ADR", readerToken);
        assertThat(filtered.statusCode()).isEqualTo(200);
        var filteredData = JSON.readTree(filtered.body()).at("/data");
        assertThat(filteredData.path("totalElements").asInt()).isEqualTo(1);
        assertThat(filteredData.at("/items/0/templateId").asString()).isEqualTo(wsActive2.toString());

        // Empty workspace still sees TENANT shared template; verify other workspace with no tenant templates returns []
        var wsBUser = UUID.randomUUID();
        UUID isolatedTenant = UUID.randomUUID();
        UUID isolatedWs = UUID.randomUUID();
        ReviewAuthorityTestServer.CONTEXTS.put(wsBUser, ReviewAuthorityTestServer.context(wsBUser, isolatedTenant,
                List.of(ReviewAuthorityTestServer.grant(isolatedWs, List.of("DEVELOPER"),
                        List.of("WORKSPACE_VIEW", "DOCUMENT_READ"), List.of()))));
        var emptyRes = get("/api/v1/workspaces/" + isolatedWs + "/templates",
                DocumentCreateApiIntegrationTest.tokenFor(wsBUser));
        assertThat(emptyRes.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(emptyRes.body()).at("/data/items").isEmpty()).isTrue();

        // API-140: detail for WORKSPACE and TENANT templates + ETag + isolation
        var wsDetail = get("/api/v1/templates/" + wsActive1, readerToken);
        assertThat(wsDetail.statusCode()).isEqualTo(200);
        assertThat(wsDetail.headers().firstValue("ETag")).contains("\"" + wsActive1 + ":version-1\"");
        assertThat(wsDetail.headers().firstValue("Cache-Control")).contains("no-store");

        var tenantDetail = get("/api/v1/templates/" + tenantShared, readerToken);
        assertThat(tenantDetail.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(tenantDetail.body()).at("/data/scopeType").asString()).isEqualTo("TENANT");

        assertProblem(get("/api/v1/templates/" + otherWsTpl, readerToken), 403, "TEMPLATE_FORBIDDEN");
        assertProblem(get("/api/v1/templates/" + otherTenantTpl, readerToken), 404, "TEMPLATE_NOT_FOUND");
        assertProblem(get("/api/v1/templates/" + UUID.randomUUID(), readerToken), 404, "TEMPLATE_NOT_FOUND");
        assertProblem(get("/api/v1/templates/" + wsActive1 + "?foo=bar", readerToken), 400, "INVALID_REQUEST");

        // Read-only invariant: no template_audits rows written by GETs
        try (var c = admin(); var st = c.prepareStatement(
                "SELECT count(*) FROM document.template_audits WHERE tenant_id = ?")) {
            st.setObject(1, tenant);
            try (var rs = st.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1)).isZero();
            }
        }
    }

    private UUID seedTemplate(UUID tenantId, String scopeType, UUID scopeRef, String name, String docType,
            String status, int versionNo) throws Exception {
        UUID templateId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        try (var c = admin()) {
            try (var st = c.prepareStatement("""
                    INSERT INTO document.document_templates
                        (template_id, tenant_id, scope_type, scope_ref, name, document_type, status)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """)) {
                st.setObject(1, templateId);
                st.setObject(2, tenantId);
                st.setString(3, scopeType);
                st.setObject(4, scopeRef);
                st.setString(5, name);
                st.setString(6, docType);
                st.setString(7, status);
                st.executeUpdate();
            }
            try (var st = c.prepareStatement("""
                    INSERT INTO document.template_versions
                        (template_version_id, tenant_id, template_id, version_no, structure_ref,
                         sections, placeholders, formatting_rules, published_at)
                    VALUES (?, ?, ?, ?, ?, '[]'::jsonb, '[]'::jsonb, '{}'::jsonb, CURRENT_TIMESTAMP)
                    """)) {
                st.setObject(1, versionId);
                st.setObject(2, tenantId);
                st.setObject(3, templateId);
                st.setInt(4, versionNo);
                st.setString(5, "template://" + templateId + "/v" + versionNo);
                st.executeUpdate();
            }
        }
        return templateId;
    }

    @Test
    void runtimeOpenApiExposesAllTemplateOperationsMatchingStaticContract() throws Exception {
        UUID user = UUID.randomUUID();
        ReviewAuthorityTestServer.CONTEXTS.put(user, ReviewAuthorityTestServer.context(user, UUID.randomUUID(), List.of()));
        var response = get("/v3/api-docs", DocumentCreateApiIntegrationTest.tokenFor(user));
        assertThat(response.statusCode()).isEqualTo(200);
        var runtime = JSON.readTree(response.body());
        var options = new org.yaml.snakeyaml.LoaderOptions();
        options.setMaxAliasesForCollections(1000);
        var spec = JSON.readTree(JSON.writeValueAsString(new org.yaml.snakeyaml.Yaml(options)
                .load(java.nio.file.Files.readString(java.nio.file.Path.of("../../contracts/openapi/s04-document.yaml")))));

        var operations = List.of(
                new String[]{"/api/v1/workspaces/{workspaceId}/templates", "get", "api138_get"},
                new String[]{"/api/v1/workspaces/{workspaceId}/templates", "post", "api139_post"},
                new String[]{"/api/v1/templates/{templateId}", "get", "api140_get"},
                new String[]{"/api/v1/templates/{templateId}", "patch", "api141_patch"});
        for (var op : operations) {
            var actual = runtime.path("paths").path(op[0]).path(op[1]);
            var expected = spec.path("paths").path(op[0]).path(op[1]);
            assertThat(actual.isMissingNode()).as(op[1] + " " + op[0]).isFalse();
            assertThat(actual.path("operationId").asString()).isEqualTo(op[2]);
            assertThat(expected.path("operationId").asString()).isEqualTo(op[2]);
            assertThat(actual.path("responses").propertyNames())
                    .containsExactlyInAnyOrderElementsOf(expected.path("responses").propertyNames());
        }
    }

    private static void assertProblem(HttpResponse<String> response, int status, String expectedCode) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow())
                .startsWith("application/problem+json");
        assertThat(JSON.readTree(response.body()).path("code").asString()).isEqualTo(expectedCode);
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET();
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
