package com.livingdocs.document;

import static org.assertj.core.api.Assertions.assertThat;

import com.livingdocs.document.ReviewApiIntegrationTest.Fixture;
import java.net.URI;
import java.net.http.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.import=", "springdoc.api-docs.enabled=true",
                "spring.datasource.hikari.maximum-pool-size=1"})
class TemplateVersionApiIntegrationTest extends PostgresTestSupport {
    @DynamicPropertySource
    static void authority(DynamicPropertyRegistry registry) {
        registry.add("spring.config.import", () -> "");
        registry.add("livingdocs.authorization.access-context-uri", ReviewAuthorityTestServer::uri);
        registry.add("livingdocs.authorization.access-context-allow-insecure-http", () -> true);
    }
    @LocalServerPort int port;
    private final JsonMapper json = new JsonMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    private Fixture actor() throws Exception {
        return ReviewCommentsApiIntegrationTest.readable();
    }

    private UUID template(Fixture f, UUID workspace) throws Exception {
        UUID id = UUID.randomUUID();
        ReviewApiIntegrationTest.execute(
                "INSERT INTO document.document_templates(template_id,tenant_id,scope_type,scope_ref,name,document_type) "
                + "VALUES (?,?,'WORKSPACE',?,'API-144 Template','POLICY')",
                id, f.tenant(), workspace);
        return id;
    }

    private void version(Fixture f, UUID template, int number, String date) throws Exception {
        ReviewApiIntegrationTest.execute(
                "INSERT INTO document.template_versions(template_version_id,tenant_id,template_id,version_no,structure_ref,published_at) "
                + "VALUES (?,?,?,?,?,?::timestamptz)",
                UUID.randomUUID(), f.tenant(), template, number, "test://structure/" + number, date);
    }

    private HttpResponse<String> get(Fixture f, UUID template, String query) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                + "/api/v1/templates/" + template + "/versions" + query))
                .header("Authorization", "Bearer " + ReviewCommentsApiIntegrationTest.tokenFor(f))
                .header("X-Correlation-ID", "liv206-template-versions")
                .GET().build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode data(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        return json.readTree(response.body()).path("data");
    }

    @Test
    void historyIsNewestFirstAndPaged() throws Exception {
        var f = actor();
        var template = template(f, f.workspace());
        version(f, template, 1, "2026-01-01T00:00:00Z");
        version(f, template, 2, "2026-01-02T00:00:00Z");

        var first = data(get(f, template, "?page=0&size=1"));
        assertThat(first.path("templateId").asText()).isEqualTo(template.toString());
        assertThat(first.path("totalElements").asLong()).isEqualTo(2);
        assertThat(first.path("items").size()).isEqualTo(1);
        assertThat(first.path("items").get(0).path("versionNo").asInt()).isEqualTo(2);

        var second = data(get(f, template, "?page=1&size=1"));
        assertThat(second.path("items").size()).isEqualTo(1);
        assertThat(second.path("items").get(0).path("versionNo").asInt()).isEqualTo(1);
    }

    @Test
    void workspaceScopeAndReadPermissionAreEnforced() throws Exception {
        var f = actor();
        var outside = template(f, UUID.randomUUID());
        assertThat(get(f, outside, "").statusCode()).isEqualTo(404);

        ReviewCommentsApiIntegrationTest.grant(f, f.tenant(), f.workspace(),
                java.util.List.of("DEVELOPER"), java.util.List.of("WORKSPACE_VIEW"),
                java.util.List.of(f.repository()));

        var inside = template(f, f.workspace());
        assertThat(get(f, inside, "").statusCode()).isEqualTo(403);
    }
}
