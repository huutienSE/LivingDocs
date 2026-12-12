package com.livingdocs.document;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jose.crypto.RSASSASigner;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.json.JsonMapper;
import static com.livingdocs.document.ReviewApiIntegrationTest.*;
import static com.livingdocs.document.ReviewCommentsApiIntegrationTest.*;
import static org.assertj.core.api.Assertions.*;

/** Real S04 HTTP, Flyway, PostgreSQL and RLS; S01 authority is a controlled test receiver. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.import=", "spring.datasource.hikari.maximum-pool-size=1", "springdoc.api-docs.enabled=true"})
class DocumentSourceLinkIntegrationTest extends PostgresTestSupport {
    @LocalServerPort int port;
    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = new JsonMapper();

    @Test void authorizedPutCreatesMappingAndScopedReverseLookupReturnsExactVersion() throws Exception {
        var f = readable();
        execute("UPDATE document.document_versions SET state='DRAFT',review_stage=NULL WHERE document_version_id=?", f.version());
        grant(f, f.tenant(), f.workspace(), List.of("DEVELOPER"),
                List.of("DOCUMENT_AUTHOR", "DOCUMENT_READ", "WORKSPACE_VIEW"), List.of(f.repository()));
        String path = "/api/v1/documents/" + f.document() + "/source-links";
        String body = json.writeValueAsString(Map.of("documentVersionId", f.version(), "completeness", "COMPLETE", "links", List.of(Map.of(
                "documentVersionId", f.version(), "sourcePath", "src/main/java/Example.java",
                "symbol", "Example", "sectionRef", "overview"))));
        var put = send("PUT", path, tokenFor(f), body);
        assertThat(put.statusCode()).as(put.body()).isEqualTo(200);
        assertThat(json.readTree(put.body()).at("/data/0/documentVersionId").asString())
                .isEqualTo(f.version().toString());
        assertThat(json.readTree(put.body()).at("/data/0/sectionRef").isNull()).isTrue();
        assertThat(send("PUT", path, tokenFor(f), body).statusCode()).isEqualTo(200);
        assertThat(scalar("select count(*) from document.source_links where document_id=?", f.document()))
                .isEqualTo(1L);
        var listed = send("GET", path, tokenFor(f), null);
        assertThat(listed.statusCode()).as(listed.body()).isEqualTo(200);
        assertThat(json.readTree(listed.body()).at("/data/0/sourcePath").asString())
                .isEqualTo("src/main/java/Example.java");

        String lookupPath = "/internal/v1/documents/source-links/lookup";
        String lookup = json.writeValueAsString(Map.of("tenantId", f.tenant(), "workspaceId", f.workspace(),
                "repositoryConnectionId", f.repository(), "changedPaths", List.of("src/main/java/Example.java")));
        var matched = send("POST", lookupPath, serviceToken(f), lookup);
        assertThat(matched.statusCode()).as(matched.body()).isEqualTo(200);
        assertThat(json.readTree(matched.body()).at("/data/status").asString()).isEqualTo("COMPLETE");
        assertThat(json.readTree(matched.body()).at("/data/matches/0/documentVersionId").asString())
                .isEqualTo(f.version().toString());
        var symbolMatch = send("POST", lookupPath, serviceToken(f),
                lookup.replace("\"changedPaths\"", "\"symbol\":\"Example\",\"changedPaths\""));
        assertThat(json.readTree(symbolMatch.body()).at("/data/status").asString()).isEqualTo("COMPLETE");
        var otherSymbol = send("POST", lookupPath, serviceToken(f),
                lookup.replace("\"changedPaths\"", "\"symbol\":\"Other\",\"changedPaths\""));
        assertThat(json.readTree(otherSymbol.body()).at("/data/status").asString()).isEqualTo("COMPLETE");
        var empty = send("POST", lookupPath, serviceToken(f), lookup.replace("Example.java", "Other.java"));
        assertThat(json.readTree(empty.body()).at("/data/status").asString()).isEqualTo("COMPLETE");
        assertThat(json.readTree(empty.body()).at("/data/matches").size()).isZero();
        assertThat(send("POST", lookupPath, serviceToken(f), lookup.replace(f.tenant().toString(),
                UUID.randomUUID().toString())).statusCode()).isEqualTo(403);
        assertThat(send("POST", lookupPath, tokenFor(f), lookup).statusCode()).isEqualTo(401);
    }

    @Test void revokedOrCrossTenantWriterCannotReplaceLinks() throws Exception {
        var owner = readable();
        var outsider = readable();
        grant(owner, owner.tenant(), owner.workspace(), List.of("DEVELOPER"),
                List.of("DOCUMENT_AUTHOR", "WORKSPACE_VIEW"), List.of(owner.repository()));
        String body = json.writeValueAsString(Map.of("documentVersionId", owner.version(), "completeness", "COMPLETE", "links", List.of(Map.of(
                "documentVersionId", owner.version(), "sourcePath", "src/A.java"))));
        String path = "/api/v1/documents/" + owner.document() + "/source-links";
        assertThat(send("PUT", path, tokenFor(outsider), body).statusCode()).isIn(403, 404);
        ReviewAuthorityTestServer.FRESH_DECISIONS.put(owner.actor(), "DENY");
        try { assertThat(send("PUT", path, tokenFor(owner), body).statusCode()).isEqualTo(403); }
        finally { ReviewAuthorityTestServer.FRESH_DECISIONS.remove(owner.actor()); }
        assertThat(scalar("select count(*) from document.source_links where document_id=?", owner.document()))
                .isEqualTo(0L);
    }

    @Test void unassessedVersionPreventsCompleteCoverageEvenWhenNoPathMatches() throws Exception {
        var f = writable();
        String lookup = lookup(f, List.of("unrelated.java"), 0, 1);
        var initial = json.readTree(send("POST", "/internal/v1/documents/source-links/lookup", serviceToken(f), lookup).body()).path("data");
        assertThat(initial.path("status").asString()).isEqualTo("PARTIAL");
        assertThat(initial.path("incompleteVersionCount").asLong()).isEqualTo(1);
        String path = "/api/v1/documents/" + f.document() + "/source-links";
        assertThat(send("PUT", path, tokenFor(f), mapping(f.version(), "UNMAPPED", List.of())).statusCode()).isEqualTo(200);
        var assessed = json.readTree(send("POST", "/internal/v1/documents/source-links/lookup", serviceToken(f), lookup).body()).path("data");
        assertThat(assessed.path("status").asString()).isEqualTo("COMPLETE");
        assertThat(assessed.path("evaluatedVersionCount").asLong()).isEqualTo(1);
        assertThat(assessed.path("matches").size()).isZero();
        assertThat(assessed.path("mappingFingerprint").asString()).isNotEqualTo(initial.path("mappingFingerprint").asString());
        assertThat(send("PUT", path, tokenFor(f), mapping(f.version(), "INCOMPLETE", List.of())).statusCode()).isEqualTo(200);
        assertThat(json.readTree(send("POST", "/internal/v1/documents/source-links/lookup", serviceToken(f), lookup).body())
                .at("/data/status").asString()).isEqualTo("PARTIAL");
    }

    @Test void replacingDraftMappingRetainsPublishedHistoryAndExcludesRejectedVersions() throws Exception {
        var f = writable();
        String path = "/api/v1/documents/" + f.document() + "/source-links";
        assertThat(send("PUT", path, tokenFor(f), mapping(f.version(), "COMPLETE",
                List.of(Map.of("documentVersionId", f.version(), "sourcePath", "src/A.java")))).statusCode()).isEqualTo(200);
        execute("UPDATE document.document_versions SET state='PUBLISHED' WHERE document_version_id=?", f.version());
        UUID draft = UUID.randomUUID();
        execute("INSERT INTO document.document_versions(document_version_id,tenant_id,document_id,version_no,state,creator_actor_ref) VALUES (?,?,?,2,'DRAFT','fixture')", draft, f.tenant(), f.document());
        assertThat(send("PUT", path, tokenFor(f), mapping(draft, "COMPLETE",
                List.of(Map.of("documentVersionId", draft, "sourcePath", "src/A.java")))).statusCode()).isEqualTo(200);
        var result = json.readTree(send("POST", "/internal/v1/documents/source-links/lookup", serviceToken(f),
                lookup(f, List.of("src/A.java"), 0, 1)).body()).path("data");
        assertThat(result.path("status").asString()).isEqualTo("COMPLETE");
        assertThat(result.path("evaluatedVersionCount").asLong()).isEqualTo(2);
        assertThat(result.path("hasMore").asBoolean()).isTrue();
        var second = json.readTree(send("POST", "/internal/v1/documents/source-links/lookup", serviceToken(f),
                lookup(f, List.of("src/A.java"), 1, 1)).body()).path("data");
        assertThat(second.path("mappingFingerprint").asString()).isEqualTo(result.path("mappingFingerprint").asString());
        assertThat(second.path("hasMore").asBoolean()).isFalse();
        assertThat(second.at("/matches/0/documentVersionId").asString()).isNotEqualTo(result.at("/matches/0/documentVersionId").asString());
        assertThat(send("GET", path, tokenFor(f), null).body()).contains(f.version().toString(), draft.toString());
        assertThat(send("PUT", path, tokenFor(f), mapping(f.version(), "UNMAPPED", List.of())).statusCode()).isEqualTo(409);
        execute("UPDATE document.document_versions SET state='REJECTED' WHERE document_version_id=?", draft);
        var active = json.readTree(send("POST", "/internal/v1/documents/source-links/lookup", serviceToken(f),
                lookup(f, List.of("src/A.java"), 0, 100)).body()).path("data");
        assertThat(active.path("evaluatedVersionCount").asLong()).isEqualTo(1);
        assertThat(active.path("matches").size()).isEqualTo(1);
        assertThat(active.at("/matches/0/documentVersionId").asString()).isEqualTo(f.version().toString());
    }

    private Fixture writable() throws Exception {
        var f = readable();
        execute("UPDATE document.document_versions SET state='DRAFT',review_stage=NULL WHERE document_version_id=?", f.version());
        grant(f, f.tenant(), f.workspace(), List.of("DEVELOPER"),
                List.of("DOCUMENT_AUTHOR", "DOCUMENT_READ", "WORKSPACE_VIEW"), List.of(f.repository()));
        return f;
    }

    private String mapping(UUID version, String completeness, List<?> links) {
        return json.writeValueAsString(Map.of("documentVersionId", version, "completeness", completeness, "links", links));
    }

    private String lookup(Fixture f, List<String> paths, int page, int size) {
        return json.writeValueAsString(Map.of("tenantId", f.tenant(), "workspaceId", f.workspace(),
                "repositoryConnectionId", f.repository(), "changedPaths", paths, "page", page, "size", size));
    }

    @Test void runtimeOpenApiShowsImplementedSourceLinkOperationsAndExamples() throws Exception {
        var f = readable();
        var response = send("GET", "/v3/api-docs", tokenFor(f), null);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        var paths = json.readTree(response.body()).path("paths");
        String publicPath = "/api/v1/documents/{documentId}/source-links";
        assertThat(paths.path(publicPath).path("get").path("operationId").asString()).isEqualTo("api103_get");
        assertThat(paths.path(publicPath).path("put").path("operationId").asString()).isEqualTo("api170_put");
        assertThat(paths.path("/internal/v1/documents/source-links/lookup").path("post").path("operationId").asString())
                .isEqualTo("api171_post");
        var replaceExample = paths.path(publicPath).path("put").path("requestBody")
                .path("content").path("application/json").path("example");
        if (replaceExample.isTextual()) replaceExample = json.readTree(replaceExample.asString());
        assertThat(replaceExample.at("/links/0/sourcePath").asString())
                .isEqualTo("src/main/java/com/example/OrderService.java");
        var lookupExample = paths.path("/internal/v1/documents/source-links/lookup").path("post")
                .path("requestBody").path("content").path("application/json").path("example");
        if (lookupExample.isTextual()) lookupExample = json.readTree(lookupExample.asString());
        assertThat(lookupExample.at("/changedPaths/0").asString())
                .isEqualTo("src/main/java/com/example/OrderService.java");
    }

    private HttpResponse<String> send(String method, String path, String bearer, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + bearer).header("X-Correlation-ID", "c2-source-links");
        if (body != null) request.header("Content-Type", "application/json");
        if ("PUT".equals(method)) request.PUT(HttpRequest.BodyPublishers.ofString(body));
        else if ("POST".equals(method)) request.POST(HttpRequest.BodyPublishers.ofString(body));
        else request.GET();
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String serviceToken(Fixture f) throws Exception {
        var claims = new JWTClaimsSet.Builder().subject("workload:s03").issuer(ISSUER)
                .audience("livingdocs-s04-internal").issueTime(Date.from(Instant.now().minusSeconds(5)))
                .expirationTime(Date.from(Instant.now().plusSeconds(60)))
                .claim("token_use", "service").claim("operation", "document-mapping:lookup")
                .claim("http_method", "POST").claim("http_path", "/internal/v1/documents/source-links/lookup")
                .claim("tenant_id", f.tenant().toString()).claim("workspace_id", f.workspace().toString())
                .claim("repository_connection_id", f.repository().toString()).build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(KEY));
        return jwt.serialize();
    }
}
