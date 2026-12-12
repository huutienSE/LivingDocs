package com.livingdocs.document;

import com.livingdocs.document.model.ContentFormat;
import com.livingdocs.document.model.ContentHash;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.livingdocs.document.ReviewApiIntegrationTest.*;
import static com.livingdocs.document.ReviewCommentsApiIntegrationTest.readable;
import static org.assertj.core.api.Assertions.assertThat;

/** Real S04 HTTP/PostgreSQL/RLS with a scoped test signing authority. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.import=", "spring.datasource.hikari.maximum-pool-size=1"})
class DocumentContextIntegrationTest extends PostgresTestSupport {
    private static final String PATH = "/internal/v1/documents/context";
    @LocalServerPort int port;
    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = new JsonMapper();

    @Test void onlyAuditPinnedCurrentPublishedContentIsExported() throws Exception {
        var f = readable();
        UUID content = UUID.randomUUID();
        String text = "# Retry\nThe retry limit is five.";
        String hash = ContentHash.digest(ContentFormat.MARKDOWN, text);
        execute("""
                update document.document_versions set state='PUBLISHED', review_stage=null, published_at=now(),
                    source_sha=?,source_target_kind='TRACKED_BRANCH',source_target_ref='refs/heads/main',
                    source_config_revision='fixture-config' where document_version_id=?
                """, "a".repeat(40), f.version());
        execute("""
                insert into document.content_revisions(content_revision_id, tenant_id, document_version_id,
                  revision_no, content_ref, content_text, content_format, origin, actor_kind, actor_ref,
                  hash_algorithm, content_hash, provenance_verified, predecessor_id)
                values (?,?,?,2,'fixture-content',?,'MARKDOWN','SYSTEM_GENERATED','SYSTEM_OPERATION','fixture',?,?,true,
                    (select content_revision_id from document.content_revisions
                        where document_version_id=? and revision_no=1))
                """,
                content, f.tenant(), f.version(), text, ContentHash.ALGORITHM, hash, f.version());
        execute("""
                insert into document.document_audits(tenant_id,document_id,document_version_id,workspace_id,
                  repository_connection_id,actor_ref,action,new_state,metadata)
                select ?,?,?,?,?,'fixture','DOCUMENT_PUBLISHED','PUBLISHED',
                   jsonb_build_object('contentRevisionId',cast(? as text),'newRevision',revision)
                from document.document_versions where document_version_id=?
                """, f.tenant(), f.document(), f.version(), f.workspace(), f.repository(), content, f.version());

        var metadata = send(token(f, "workload:s05", true), request(f, false));
        assertThat(metadata.statusCode()).as(metadata.body()).isEqualTo(200);
        assertThat(metadata.body()).doesNotContain(text, "\"text\"");
        var response = send(token(f, "workload:s05", true), request(f, true));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        var item = json.readTree(response.body()).at("/data/items/0");
        assertThat(item.path("contentRevisionId").asString()).isEqualTo(content.toString());
        assertThat(item.path("text").asString()).isEqualTo(text);

        UUID newer = UUID.randomUUID();
        execute("""
                insert into document.document_versions(document_version_id,tenant_id,document_id,version_no,
                    state,published_at,creator_actor_ref) values (?,?,?,2,'SUPERSEDED',now(),'fixture')
                """, newer, f.tenant(), f.document());
        assertThat(send(token(f, "workload:s05", true), request(f, true)).statusCode()).isEqualTo(409);
        assertThat(send(token(f, "workload:s05", true), request(f, false)).body()).contains("NOT_INDEXABLE");
    }

    @Test void wrongOperationIdentityAndClaimsNeverReadContext() throws Exception {
        var f = readable();
        var other = readable();
        assertThat(send(token(f, "workload:s03", true), request(f, false)).statusCode()).isIn(401, 403);
        assertThat(send(token(f, "workload:s05", false), request(f, false)).statusCode()).isEqualTo(403);
        assertThat(send(token(other, "workload:s05", true), request(f, false)).statusCode()).isEqualTo(403);
        Map<String, Object> crossDocument = request(f, false);
        crossDocument.put("documentIds", List.of(other.document()));
        assertThat(send(token(f, "workload:s05", true), crossDocument).statusCode()).isEqualTo(404);
        assertThat(send(token(other, "workload:s05", true), request(other, false)).statusCode()).isEqualTo(200);
    }

    private Map<String, Object> request(Fixture fixture, boolean content) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("scope", Map.of("tenantId", fixture.tenant(), "workspaceId", fixture.workspace(),
                "repositoryConnectionId", fixture.repository()));
        body.put("view", content ? "CONTENT" : "METADATA");
        body.put("documentIds", List.of(fixture.document()));
        if (content) body.put("documentVersionId", fixture.version());
        return body;
    }

    private HttpResponse<String> send(String token, Map<String, Object> body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + PATH))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String token(Fixture f, String caller, boolean revisions) throws Exception {
        var builder = new JWTClaimsSet.Builder().subject(caller).issuer(ISSUER)
                .audience("livingdocs-s04-internal").issueTime(Date.from(Instant.now().minusSeconds(5)))
                .expirationTime(Date.from(Instant.now().plusSeconds(60)))
                .claim("token_use", "service").claim("operation", "document-context:read")
                .claim("http_method", "POST").claim("http_path", PATH)
                .claim("tenant_id", f.tenant().toString()).claim("workspace_id", f.workspace().toString())
                .claim("repository_connection_id", f.repository().toString());
        if (revisions) builder.claim("binding_revision", 1L).claim("authz_revision", 2L);
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), builder.build());
        jwt.sign(new RSASSASigner(KEY));
        return jwt.serialize();
    }
}
