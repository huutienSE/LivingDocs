package com.livingdocs.document;

import java.net.URI;
import java.net.http.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static com.livingdocs.document.ReviewApiIntegrationTest.*;
import static com.livingdocs.document.ReviewCommentsApiIntegrationTest.*;
import static org.assertj.core.api.Assertions.*;

/** Real PostgreSQL/RLS and HTTP; authority is a controlled test receiver, not live S01/S02. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.import=", "springdoc.api-docs.enabled=true", "spring.datasource.hikari.maximum-pool-size=1"})
class DocumentReadApiIntegrationTest extends PostgresTestSupport {
    @LocalServerPort int port;
    private final JsonMapper json = new JsonMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    private String document(Fixture f) { return "/api/v1/documents/" + f.document(); }
    private HttpResponse<String> get(String path, Fixture f, Map<String,String> headers) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("X-Correlation-ID", "liv164-reads");
        if (f != null) req.header("Authorization", "Bearer " + tokenFor(f));
        headers.forEach(req::header);
        return http.send(req.GET().build(), HttpResponse.BodyHandlers.ofString());
    }
    private JsonNode data(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        return json.readTree(response.body()).path("data");
    }
    private void problem(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/problem+json");
        assertThat(json.readTree(response.body()).path("correlationId").asString()).isEqualTo("liv164-reads");
    }
    @Test void metadataSelectsLatestEvenWhenItIsDraftAndDoesNotPretendCurrentPublished() throws Exception {
        var f=readable(); var id=UUID.randomUUID();
        execute("INSERT INTO document.document_versions(document_version_id,tenant_id,document_id,version_no,state,creator_actor_ref) VALUES (?,?,?,2,'DRAFT','creator')",id,f.tenant(),f.document());
        var response=get(document(f),f,Map.of()); var d=data(response);
        assertThat(d.path("documentId").asString()).isEqualTo(f.document().toString());
        assertThat(d.path("workspaceId").asString()).isEqualTo(f.workspace().toString());
        assertThat(d.path("latestVersionId").asString()).isEqualTo(id.toString());
        assertThat(response.body()).doesNotContain("currentPublishedVersionId","tenantId");
    }
    @Test void createThroughApi100ThenReadMetadataWithoutVersions() throws Exception {
        var f=readable();
        grant(f,f.tenant(),f.workspace(),List.of("DEVELOPER"),List.of("WORKSPACE_VIEW","DOCUMENT_AUTHOR","DOCUMENT_READ"),List.of(f.repository()));
        var collection=scalar("SELECT collection_id FROM document.documents WHERE document_id=?",f.document());
        String body=json.writeValueAsString(Map.of("title","New document","collectionId",collection.toString(),"repositoryConnectionId",f.repository()));
        var created=http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/workspaces/"+f.workspace()+"/documents"))
            .header("Authorization","Bearer "+tokenFor(f)).header("Content-Type","application/json").header("Idempotency-Key",UUID.randomUUID().toString())
            .POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        var d=data(get(created.headers().firstValue("Location").orElseThrow(),f,Map.of()));
        assertThat(d.path("latestVersionId").isNull()).isTrue();
        assertThat(d.path("ownershipRef").asString()).isEqualTo(f.actor().toString());
    }
    @Test void allGrantedReadRolesWorkWithoutFreshAuthorization() throws Exception {
        var f=readable();int before=ReviewAuthorityTestServer.FRESH_CALLS.getOrDefault(f.actor(),0);
        for(String role:List.of("DEVELOPER","STAFF","MANAGER","TECHNICAL_LEAD")) {
            grant(f,f.tenant(),f.workspace(),List.of(role),List.of("DOCUMENT_READ","WORKSPACE_VIEW"),List.of(f.repository()));
            data(get(document(f),f,Map.of()));
        }
        assertThat(ReviewAuthorityTestServer.FRESH_CALLS.getOrDefault(f.actor(),0)).isEqualTo(before);
    }
    @Test void scopeIsCheckedAndPooledConnectionsDoNotLeakTenant() throws Exception {
        var f=readable();var other=readable();
        problem(get(document(other),f,Map.of()),404);
        for(var scope:List.of(new UUID[]{f.tenant(),other.workspace(),f.repository()},new UUID[]{f.tenant(),f.workspace(),other.repository()})) {
            grant(f,scope[0],scope[1],List.of("DEVELOPER"),List.of("DOCUMENT_READ","WORKSPACE_VIEW"),List.of(scope[2]));
            problem(get(document(f),f,Map.of()),404);
            data(get(document(other),other,Map.of()));
        }
    }
    @Test void authorityFailuresAndInvalidRequestsFailClosed() throws Exception {
        var f=readable(); problem(get(document(f),null,Map.of()),401);
        problem(get(document(f)+"?tenantId=x",f,Map.of()),400);
        problem(get("/api/v1/documents/not-a-uuid",f,Map.of()),400);
        problem(get(document(f),f,Map.of("Accept","application/xml")),406);
        ReviewAuthorityTestServer.STATUSES.put(f.actor(),503);
        try { problem(get(document(f),f,Map.of()),503); } finally { ReviewAuthorityTestServer.STATUSES.remove(f.actor()); }
        grant(f,f.tenant(),f.workspace(),List.of("DEVELOPER"),List.of("WORKSPACE_VIEW"),List.of());
        problem(get(document(f),f,Map.of()),403);
    }
    @Test void versionHistoryIsPagedNewestFirstAndContainsNoContent() throws Exception {
        var f=readable();var newer=UUID.randomUUID();
        execute("INSERT INTO document.document_versions(document_version_id,tenant_id,document_id,version_no,state,creator_actor_ref) VALUES (?,?,?,2,'DRAFT','creator')",newer,f.tenant(),f.document());
        var first=data(get(document(f)+"/versions?size=1",f,Map.of()));
        assertThat(first.path("totalElements").asLong()).isEqualTo(2);
        assertThat(first.path("items").get(0).path("versionId").asString()).isEqualTo(newer.toString());
        var second=data(get(document(f)+"/versions?page=1&size=1",f,Map.of()));
        assertThat(second.path("items").get(0).path("versionId").asString()).isEqualTo(f.version().toString());
        assertThat(second.toString()).doesNotContain("contentRef","contentText","contentFormat");
        assertThat(data(get(document(f)+"/versions?page=2&size=1",f,Map.of())).path("items").size()).isZero();
    }
    @Test void emptyDocumentHasEmptyHistoryAndInvalidPagingIsRejected() throws Exception {
        var f=readable();var empty=UUID.randomUUID();
        execute("INSERT INTO document.documents(document_id,tenant_id,collection_id,repository_connection_id,title,ownership_ref) SELECT ?,tenant_id,collection_id,repository_connection_id,'empty','creator' FROM document.documents WHERE document_id=?",empty,f.document());
        var d=data(get("/api/v1/documents/"+empty+"/versions",f,Map.of()));
        assertThat(d.path("items").size()).isZero();assertThat(d.path("totalElements").asLong()).isZero();
        for(String q:List.of("page=-1","size=0","size=101","size=","page=x","page=0&page=1","sort=desc","page=2147483647&size=100"))
            problem(get(document(f)+"/versions?"+q,f,Map.of()),400);
        problem(get(document(f)+"/versions",readable(),Map.of()),404);
        problem(get("/api/v1/documents/"+UUID.randomUUID()+"/versions",f,Map.of()),404);
    }
}
