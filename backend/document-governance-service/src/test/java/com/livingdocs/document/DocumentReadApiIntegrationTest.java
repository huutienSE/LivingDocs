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
        properties = {"spring.config.import=", "springdoc.api-docs.enabled=true", "spring.datasource.hikari.maximum-pool-size=1",
                "livingdocs.source-resolve.uri="})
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
    private void problem(HttpResponse<String> response, int status, String expectedCode) {
        problem(response, status);
        assertThat(json.readTree(response.body()).path("code").asString()).isEqualTo(expectedCode);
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
    private String version(Fixture f) { return "/api/v1/document-versions/"+f.version(); }

    @Test void evidencePagesUseExactVersionAndDeterministicOrder() throws Exception {
        var f = readable();
        var ids = List.of(UUID.randomUUID(), UUID.randomUUID()).stream()
                .sorted(Comparator.comparing(UUID::toString)).toList();
        for (var id : ids.reversed()) {
            execute("""
                    INSERT INTO document.document_evidence_refs
                           (document_evidence_id,tenant_id,document_version_id,evidence_type,artifact_ref,attached_at)
                    VALUES (?,?,?,'DIFF','artifact://stored-diff', TIMESTAMPTZ '2099-01-01 00:00:00+00')
                    """, id, f.tenant(), f.version());
        }
        String path = version(f) + "/evidence";
        var response = get(path + "?size=1", f, Map.of());
        var first = data(response);
        assertThat(json.readTree(response.body()).path("code").asString()).isEqualTo("DOCUMENT_EVIDENCE_LOADED");
        assertThat(response.headers().firstValue("X-Correlation-ID")).contains("liv164-reads");
        assertThat(first.path("totalElements").asLong()).isEqualTo(3);
        assertThat(first.path("sourceBinding").path("headSha").asString()).isEqualTo("a".repeat(40));
        assertThat(first.path("sourceBinding").path("targetRef").isNull()).isTrue();
        var row = first.path("evidence").get(0);
        assertThat(row.path("ref").asString()).isEqualTo(ids.getFirst().toString());
        assertThat(row.path("artifactRef").asString()).isEqualTo("artifact://stored-diff");
        assertThat(row.path("sourceRef").isNull()).isTrue();
        assertThat(data(get(path + "?page=1&size=1", f, Map.of())).path("evidence").get(0).path("ref").asString())
                .isEqualTo(ids.getLast().toString());
        assertThat(data(get(path + "?page=3&size=1", f, Map.of())).path("evidence").size()).isZero();

        UUID empty = UUID.randomUUID();
        execute("""
                INSERT INTO document.document_versions
                       (document_version_id,tenant_id,document_id,version_no,state,creator_actor_ref)
                VALUES (?,?,?,2,'DRAFT','creator')
                """, empty, f.tenant(), f.document());
        var emptyPage = data(get("/api/v1/document-versions/" + empty + "/evidence", f, Map.of()));
        assertThat(emptyPage.path("evidence").isArray()).isTrue();
        assertThat(emptyPage.path("evidence").size()).isZero();
        assertThat(emptyPage.path("totalElements").asLong()).isZero();
        assertThat(emptyPage.path("page").asInt(-1)).isZero();
        assertThat(emptyPage.path("size").asInt()).isEqualTo(20);
        assertThat(scalar("SELECT revision FROM document.document_versions WHERE document_version_id=?", f.version()))
                .isEqualTo(0L);

        var legacyDocument = UUID.randomUUID();
        var legacyVersion = UUID.randomUUID();
        execute("""
                INSERT INTO document.documents(document_id,tenant_id,collection_id,title,ownership_ref)
                SELECT ?,tenant_id,collection_id,'Unbound legacy document','creator'
                FROM document.documents WHERE document_id=?
                """, legacyDocument, f.document());
        execute("""
                INSERT INTO document.document_versions
                       (document_version_id,tenant_id,document_id,version_no,state,creator_actor_ref)
                VALUES (?,?,?,1,'DRAFT','creator')
                """, legacyVersion, f.tenant(), legacyDocument);
        var legacy = data(get("/api/v1/document-versions/" + legacyVersion + "/evidence", f, Map.of()));
        assertThat(legacy.path("sourceBinding").isNull()).isTrue();
        assertThat(legacy.path("evidence").size()).isZero();
    }

    @Test void evidenceUsesReadGrantsAndFailsClosedWithoutAuthority() throws Exception {
        var f = readable();
        var outsider = readable();
        String path = version(f) + "/evidence";
        var unauthenticated = get(path, null, Map.of());
        problem(unauthenticated, 401);
        assertThat(unauthenticated.headers().firstValue("WWW-Authenticate")).contains("Bearer");
        problem(get(path, outsider, Map.of()), 404);
        problem(get("/api/v1/document-versions/" + UUID.randomUUID() + "/evidence", f, Map.of()), 404);
        for (String role : List.of("DEVELOPER", "STAFF", "MANAGER", "TECHNICAL_LEAD")) {
            grant(f, f.tenant(), f.workspace(), List.of(role),
                    List.of("DOCUMENT_READ", "WORKSPACE_VIEW"), List.of(f.repository()));
            assertThat(data(get(path, f, Map.of())).path("evidence").get(0).path("ref").asString())
                    .isEqualTo(f.evidence().toString());
        }
        ReviewAuthorityTestServer.STATUSES.put(f.actor(), 503);
        try {
            problem(get(path, f, Map.of()), 503);
        } finally {
            ReviewAuthorityTestServer.STATUSES.remove(f.actor());
        }
        grant(f, f.tenant(), outsider.workspace(), List.of("DEVELOPER"),
                List.of("DOCUMENT_READ", "WORKSPACE_VIEW"), List.of(f.repository()));
        problem(get(path, f, Map.of()), 404);
        grant(f, f.tenant(), f.workspace(), List.of("DEVELOPER"),
                List.of("DOCUMENT_READ", "WORKSPACE_VIEW"), List.of(outsider.repository()));
        problem(get(path, f, Map.of()), 404);
        grant(f, f.tenant(), f.workspace(), List.of("DEVELOPER"), List.of("WORKSPACE_VIEW"), List.of(f.repository()));
        problem(get(path, f, Map.of()), 403);
        data(get(version(outsider) + "/evidence", outsider, Map.of()));
        assertThat(ReviewAuthorityTestServer.FRESH_CALLS.getOrDefault(f.actor(), 0)).isZero();
    }

    @Test void evidenceRejectsInvalidTransportAndPaging() throws Exception {
        var f = readable();
        String path = version(f) + "/evidence";
        for (String query : List.of("page=-1", "size=0", "size=101", "size=", "page=x",
                "page=0&page=1", "sort=desc", "page=2147483647&size=100")) {
            problem(get(path + "?" + query, f, Map.of()), 400);
        }
        problem(get("/api/v1/document-versions/not-a-uuid/evidence", f, Map.of()), 400);
        problem(get(path, f, Map.of("Accept", "application/xml")), 406);
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + tokenFor(f)).header("X-Correlation-ID", "liv164-reads")
                .POST(HttpRequest.BodyPublishers.noBody()).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        problem(response, 405);
        assertThat(response.headers().firstValue("Allow").orElseThrow()).contains("GET");
    }

    @Test void exactVersionKeepsPersistedProvenanceAndLegacyContentReference() throws Exception {
        var f=readable(); ProvenanceTestFixtures.legacy(f.version());
        var response=get(version(f),f,Map.of()); var d=data(response);
        assertThat(d.path("versionId").asString()).isEqualTo(f.version().toString());
        assertThat(d.path("sourceSha").asString()).isEqualTo("a".repeat(40));
        assertThat(d.path("state").asString()).isEqualTo("IN_REVIEW");
        assertThat(d.path("reviewStage").asString()).isEqualTo("STAFF_REVIEW");
        assertThat(d.path("creatorActorRef").asString()).isEqualTo("test-creator");
        assertThat(d.path("content").isNull()).isTrue();
        assertThat(d.path("contentRef").asString()).isEqualTo("test://original-content");
        assertThat(response.headers().firstValue("ETag").orElseThrow()).startsWith("\""+f.version()+":revision-0:context-");
        assertThat(scalar("SELECT revision FROM document.document_versions WHERE document_version_id=?",f.version())).isEqualTo(0L);
    }
    @Test void latestContentBelongsToRequestedVersionAndPreservesEmptyText() throws Exception {
        var f=readable();
        execute("INSERT INTO document.content_revisions(tenant_id,document_version_id,revision_no,content_ref,editor_identity_id,content_text,content_format) VALUES (?,?,2,'local://revision-2',?,'# Markdown','MARKDOWN')",f.tenant(),f.version(),f.actor());
        var d=data(get(version(f),f,Map.of()));
        assertThat(d.path("content").asString()).isEqualTo("# Markdown");
        assertThat(d.path("contentFormat").asString()).isEqualTo("MARKDOWN");
        assertThat(d.path("contentRevisionNo").asInt()).isEqualTo(2);
        assertThat(d.path("editorIdentityId").asString()).isEqualTo(f.actor().toString());
        execute("INSERT INTO document.content_revisions(tenant_id,document_version_id,revision_no,content_ref,editor_identity_id,content_text,content_format) VALUES (?,?,3,'local://revision-3',?,'','TEXT')",f.tenant(),f.version(),f.actor());
        var empty=data(get(version(f),f,Map.of()));
        assertThat(empty.path("content").asString()).isEmpty();assertThat(empty.path("contentFormat").asString()).isEqualTo("TEXT");
        var id=UUID.randomUUID();
        execute("INSERT INTO document.document_versions(document_version_id,tenant_id,document_id,version_no,state,creator_actor_ref) VALUES (?,?,?,2,'DRAFT','creator')",id,f.tenant(),f.document());
        var none=data(get("/api/v1/document-versions/"+id,f,Map.of()));
        assertThat(none.path("content").isNull()).isTrue();assertThat(none.path("contentRef").isNull()).isTrue();
        assertThat(data(get(version(f),f,Map.of())).path("contentRevisionNo").asInt()).isEqualTo(3);
    }
    @Test void representationEtagsChangeWithContentAndConditionalReadsStillCheckAuthority() throws Exception {
        var f=readable();var response=get(version(f),f,Map.of());data(response);
        var etag=response.headers().firstValue("ETag").orElseThrow();
        assertThat(com.livingdocs.document.controller.VersionEtags.require(f.version(),etag)).isZero();
        assertThat(get(version(f),f,Map.of("If-None-Match",etag)).statusCode()).isEqualTo(304);
        assertThat(get(version(f),f,Map.of("If-None-Match","*")).statusCode()).isEqualTo(304);
        execute("INSERT INTO document.content_revisions(tenant_id,document_version_id,revision_no,content_ref,editor_identity_id,content_text,content_format) VALUES (?,?,2,'local://new',?,'changed','TEXT')",f.tenant(),f.version(),f.actor());
        var changed=get(version(f),f,Map.of("If-None-Match",etag));data(changed);
        assertThat(changed.headers().firstValue("ETag").orElseThrow()).isNotEqualTo(etag);
        ReviewAuthorityTestServer.STATUSES.put(f.actor(),503);
        try { problem(get(version(f),f,Map.of("If-None-Match","*")),503); } finally { ReviewAuthorityTestServer.STATUSES.remove(f.actor()); }
        grant(f,f.tenant(),f.workspace(),List.of("DEVELOPER"),List.of("WORKSPACE_VIEW"),List.of());
        problem(get(version(f),f,Map.of("If-None-Match",etag)),403);
    }
    @Test void historyAndVersionReadsDenyMissingJwtAndForeignScope() throws Exception {
        var f=readable();var other=readable();
        for(String path:List.of(document(f)+"/versions",version(f))) {
            problem(get(path,null,Map.of()),401);problem(get(path,other,Map.of()),404);
            ReviewAuthorityTestServer.STATUSES.put(f.actor(),503);
            try { problem(get(path,f,Map.of()),503); } finally { ReviewAuthorityTestServer.STATUSES.remove(f.actor()); }
        }
        problem(get(version(f)+"?source=x",f,Map.of()),400);
        problem(get("/api/v1/document-versions/"+UUID.randomUUID(),f,Map.of()),404);
        grant(f,f.tenant(),f.workspace(),List.of("DEVELOPER"),List.of("DOCUMENT_READ","WORKSPACE_VIEW"),List.of(other.repository()));
        problem(get(version(f),f,Map.of()),404);problem(get(document(f)+"/versions",f,Map.of()),404);
    }
    @Test void wrongMethodsMatchSecurityAndMvcContracts() throws Exception {
        var f=readable();
        for(String method:List.of("POST","PUT","PATCH","DELETE")) {
            for(String path:List.of(document(f),document(f)+"/versions",version(f))) {
                var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
                    .header("Authorization","Bearer "+tokenFor(f)).header("X-Correlation-ID","liv164-reads")
                    .method(method,HttpRequest.BodyPublishers.noBody()).build();
                var response=http.send(request,HttpResponse.BodyHandlers.ofString());
                boolean versionPath=path.equals(version(f));
                boolean draftPost=method.equals("POST") && path.equals(document(f)+"/versions");
                problem(response,versionPath?405:draftPost?415:403);
                assertThat(json.readTree(response.body()).path("code").asString())
                    .isEqualTo(versionPath?"METHOD_NOT_ALLOWED":draftPost?"UNSUPPORTED_MEDIA_TYPE":"REVIEW_FORBIDDEN");
                if(versionPath) assertThat(response.headers().firstValue("Allow").orElseThrow()).contains("GET");
                else assertThat(response.headers().firstValue("Allow")).isEmpty();
            }
        }
    }
    @Test void draftCreationFailsClosedWhenResolveEndpointIsUnconfigured() throws Exception {
        var f = readable();
        grant(f, f.tenant(), f.workspace(), List.of("DEVELOPER"),
                List.of("WORKSPACE_VIEW", "DOCUMENT_READ", "DOCUMENT_AUTHOR"), List.of(f.repository()));
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + document(f) + "/versions"))
                .header("Authorization", "Bearer " + tokenFor(f)).header("X-Correlation-ID", "liv164-reads")
                .header("Content-Type", "application/json").header("Idempotency-Key", "unavailable")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"content":"Draft","targetKind":"TRACKED_BRANCH","targetRef":"refs/heads/main","sourceRelationship":"CODE_RELATED"}
                        """)).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        problem(response, 503);
        assertThat(json.readTree(response.body()).path("code").asString()).isEqualTo("SOURCE_RESOLVE_UNAVAILABLE");
        assertThat(scalar("SELECT count(*) FROM document.document_versions WHERE document_id=?", f.document())).isEqualTo(1L);
    }
    @Test void workspaceDocumentsReturnsPagedScopedMetadataAndHandlesEmptyWorkspace() throws Exception {
        var f = readable();
        var collection = scalar("SELECT collection_id FROM document.documents WHERE document_id=?", f.document());
        var secondVersionId = UUID.randomUUID();
        execute("INSERT INTO document.document_versions(document_version_id,tenant_id,document_id,version_no,state,creator_actor_ref) VALUES (?,?,?,2,'DRAFT','creator')",
                secondVersionId, f.tenant(), f.document());

        var docNoVersion = UUID.randomUUID();
        execute("INSERT INTO document.documents(document_id,tenant_id,collection_id,repository_connection_id,title,ownership_ref,status,created_at,updated_at) VALUES (?,?,?,?,?,?, 'ACTIVE', now() + interval '1 second', now() + interval '1 second')",
                docNoVersion, f.tenant(), collection, null, "Workspace Overview", f.actor().toString());

        var response = get("/api/v1/workspaces/" + f.workspace() + "/documents?page=0&size=20", f, Map.of());
        var d = data(response);
        assertThat(json.readTree(response.body()).path("code").asString()).isEqualTo("WORKSPACE_DOCUMENTS_LOADED");
        assertThat(response.body()).doesNotContain("tenantId");
        assertThat(d.path("page").asInt()).isZero();
        assertThat(d.path("size").asInt()).isEqualTo(20);
        assertThat(d.path("totalElements").asLong()).isEqualTo(2L);
        assertThat(d.path("totalPages").asInt()).isEqualTo(1);
        assertThat(d.path("items")).hasSize(2);
        assertThat(d.path("items").get(0).path("documentId").asString()).isEqualTo(docNoVersion.toString());
        assertThat(d.path("items").get(0).path("latestVersionId").isNull()).isTrue();
        assertThat(d.path("items").get(1).path("documentId").asString()).isEqualTo(f.document().toString());
        assertThat(d.path("items").get(1).path("latestVersionId").asString()).isEqualTo(secondVersionId.toString());

        var emptyWorkspace = UUID.randomUUID();
        grant(f, f.tenant(), emptyWorkspace, List.of("DEVELOPER"), List.of("DOCUMENT_READ", "WORKSPACE_VIEW"), List.of());
        var emptyData = data(get("/api/v1/workspaces/" + emptyWorkspace + "/documents", f, Map.of()));
        assertThat(emptyData.path("items")).isEmpty();
        assertThat(emptyData.path("totalElements").asLong()).isZero();
        assertThat(emptyData.path("totalPages").asInt()).isZero();
    }

    @Test void workspaceDocumentsPaginationIsDeterministicAndRejectsInvalidQueries() throws Exception {
        var f = readable();
        var collection = scalar("SELECT collection_id FROM document.documents WHERE document_id=?", f.document());
        var sameUpdatedAt = java.sql.Timestamp.from(java.time.Instant.parse("2026-12-12T00:00:00Z"));
        execute("UPDATE document.documents SET updated_at=? WHERE document_id=?", sameUpdatedAt, f.document());
        List<UUID> expectedIds = new ArrayList<>();
        expectedIds.add(f.document());
        for (int i = 0; i < 4; i++) {
            var id = UUID.randomUUID();
            expectedIds.add(id);
            execute("INSERT INTO document.documents(document_id,tenant_id,collection_id,repository_connection_id,title,ownership_ref,status,created_at,updated_at) VALUES (?,?,?,?,?,?, 'ACTIVE', ?, ?)",
                    id, f.tenant(), collection, f.repository(), "Doc " + i, f.actor().toString(), sameUpdatedAt, sameUpdatedAt);
        }
        expectedIds.sort(Comparator.comparing(UUID::toString));

        List<String> actualIds = new ArrayList<>();
        for (int page = 0; page < 3; page++) {
            var d = data(get("/api/v1/workspaces/" + f.workspace() + "/documents?page=" + page + "&size=2", f, Map.of()));
            assertThat(d.path("totalElements").asLong()).isEqualTo(5L);
            assertThat(d.path("totalPages").asInt()).isEqualTo(3);
            for (var item : d.path("items")) {
                actualIds.add(item.path("documentId").asString());
            }
        }
        assertThat(actualIds).containsExactlyElementsOf(expectedIds.stream().map(UUID::toString).toList());

        problem(get("/api/v1/workspaces/not-a-uuid/documents", f, Map.of()), 400, "INVALID_REQUEST");
        for (String q : List.of("page=-1", "size=0", "size=101", "unexpected=1", "page=abc", "page=0&page=1", "size=",
                "page=2147483647&size=100")) {
            problem(get("/api/v1/workspaces/" + f.workspace() + "/documents?" + q, f, Map.of()), 400, "INVALID_REQUEST");
        }
        problem(get("/api/v1/workspaces/" + f.workspace() + "/documents", f, Map.of("Accept", "application/xml")), 406, "NOT_ACCEPTABLE");
    }

    @Test void workspaceDocumentsEnforcesAuthScopeRlsAndReadOnlyInvariant() throws Exception {
        var f = readable();
        var other = readable();
        var collection = scalar("SELECT collection_id FROM document.documents WHERE document_id=?", f.document());
        var unlinkedDoc = UUID.randomUUID();
        var otherRepoDoc = UUID.randomUUID();
        execute("INSERT INTO document.documents(document_id,tenant_id,collection_id,repository_connection_id,title,ownership_ref,status) VALUES (?,?,?,?,?,?, 'ACTIVE')",
                unlinkedDoc, f.tenant(), collection, null, "Unlinked Doc", f.actor().toString());
        execute("INSERT INTO document.documents(document_id,tenant_id,collection_id,repository_connection_id,title,ownership_ref,status) VALUES (?,?,?,?,?,?, 'ACTIVE')",
                otherRepoDoc, f.tenant(), collection, UUID.randomUUID(), "Other Repo Doc", f.actor().toString());

        // Same-tenant, different-workspace document must not leak into f.workspace()
        var otherWorkspaceSameTenant = UUID.randomUUID();
        var otherWorkspaceCollection = UUID.randomUUID();
        var otherWorkspaceDoc = UUID.randomUUID();
        execute("INSERT INTO document.document_collections(collection_id,tenant_id,workspace_id,name,status) VALUES (?,?,?,?, 'ACTIVE')",
                otherWorkspaceCollection, f.tenant(), otherWorkspaceSameTenant, "Other Workspace Collection");
        execute("INSERT INTO document.documents(document_id,tenant_id,collection_id,repository_connection_id,title,ownership_ref,status) VALUES (?,?,?,?,?,?, 'ACTIVE')",
                otherWorkspaceDoc, f.tenant(), otherWorkspaceCollection, null, "Other Workspace Doc", f.actor().toString());

        // Cross-tenant document sharing the exact same workspaceId tests PostgreSQL RLS (passes Java policy, blocked by ld_s04_app RLS)
        var foreignTenantCollection = UUID.randomUUID();
        var foreignTenantSameWorkspaceDoc = UUID.randomUUID();
        execute("INSERT INTO document.document_collections(collection_id,tenant_id,workspace_id,name,status) VALUES (?,?,?,?, 'ACTIVE')",
                foreignTenantCollection, other.tenant(), f.workspace(), "Foreign Tenant Same Workspace");
        execute("INSERT INTO document.documents(document_id,tenant_id,collection_id,repository_connection_id,title,ownership_ref,status) VALUES (?,?,?,?,?,?, 'ACTIVE')",
                foreignTenantSameWorkspaceDoc, other.tenant(), foreignTenantCollection, null, "Foreign Tenant Doc", other.actor().toString());

        long docsBefore = ((Number) scalar("SELECT count(*) FROM document.documents")).longValue();
        long versionsBefore = ((Number) scalar("SELECT count(*) FROM document.document_versions")).longValue();
        long auditsBefore = ((Number) scalar("SELECT count(*) FROM document.document_audits")).longValue();

        // User with repo grant sees granted-repo doc + unlinked doc, never otherRepoDoc, otherWorkspaceDoc, or foreignTenantSameWorkspaceDoc
        var scoped = data(get("/api/v1/workspaces/" + f.workspace() + "/documents", f, Map.of()));
        assertThat(scoped.path("totalElements").asLong()).isEqualTo(2L);
        assertThat(scoped.path("items")).extracting(n -> n.path("documentId").asString())
                .containsExactlyInAnyOrder(f.document().toString(), unlinkedDoc.toString());

        // Pooled connection reuse across tenants (hikari.maximum-pool-size=1) must not bleed app.tenant_id
        var otherScoped = data(get("/api/v1/workspaces/" + other.workspace() + "/documents", other, Map.of()));
        assertThat(otherScoped.path("totalElements").asLong()).isEqualTo(1L);
        assertThat(otherScoped.path("items").get(0).path("documentId").asString()).isEqualTo(other.document().toString());
        var scopedAgain = data(get("/api/v1/workspaces/" + f.workspace() + "/documents", f, Map.of()));
        assertThat(scopedAgain.path("totalElements").asLong()).isEqualTo(2L);
        assertThat(scopedAgain.path("items")).extracting(n -> n.path("documentId").asString())
                .containsExactlyInAnyOrder(f.document().toString(), unlinkedDoc.toString());

        // User with empty repositoryIds sees only unlinked doc
        grant(f, f.tenant(), f.workspace(), List.of("DEVELOPER"), List.of("DOCUMENT_READ", "WORKSPACE_VIEW"), List.of());
        var unlinkedOnly = data(get("/api/v1/workspaces/" + f.workspace() + "/documents", f, Map.of()));
        assertThat(unlinkedOnly.path("totalElements").asLong()).isEqualTo(1L);
        assertThat(unlinkedOnly.path("items").get(0).path("documentId").asString()).isEqualTo(unlinkedDoc.toString());

        // Unauthenticated, cross-tenant workspace, missing permission, and S01 outage fail closed with RFC 9457 codes
        var unauth = get("/api/v1/workspaces/" + f.workspace() + "/documents", null, Map.of());
        problem(unauth, 401, "UNAUTHENTICATED");
        assertThat(unauth.headers().firstValue("WWW-Authenticate")).contains("Bearer");
        problem(get("/api/v1/workspaces/" + other.workspace() + "/documents", f, Map.of()), 403, "REVIEW_FORBIDDEN");
        grant(f, f.tenant(), f.workspace(), List.of("DEVELOPER"), List.of("WORKSPACE_VIEW"), List.of(f.repository()));
        problem(get("/api/v1/workspaces/" + f.workspace() + "/documents", f, Map.of()), 403, "REVIEW_FORBIDDEN");
        ReviewAuthorityTestServer.STATUSES.put(f.actor(), 503);
        try {
            problem(get("/api/v1/workspaces/" + f.workspace() + "/documents", f, Map.of()), 503, "AUTHORIZATION_UNAVAILABLE");
        } finally {
            ReviewAuthorityTestServer.STATUSES.remove(f.actor());
        }

        assertThat(((Number) scalar("SELECT count(*) FROM document.documents")).longValue()).isEqualTo(docsBefore);
        assertThat(((Number) scalar("SELECT count(*) FROM document.document_versions")).longValue()).isEqualTo(versionsBefore);
        assertThat(((Number) scalar("SELECT count(*) FROM document.document_audits")).longValue()).isEqualTo(auditsBefore);
    }

    @Test void staticAndRuntimeReadContractsHaveConcreteMatchingDataShapes() throws Exception {
        var f=readable();var runtime=json.readTree(get("/v3/api-docs",f,Map.of()).body());
        var options=new org.yaml.snakeyaml.LoaderOptions();options.setMaxAliasesForCollections(1000);
        var spec=json.readTree(json.writeValueAsString(new org.yaml.snakeyaml.Yaml(options).load(java.nio.file.Files.readString(java.nio.file.Path.of("../../contracts/openapi/s04-document.yaml")))));
        for(var entry:Map.of("/api/v1/workspaces/{workspaceId}/documents","DocumentSummaryList","/api/v1/documents/{documentId}","DocumentDetailsView","/api/v1/documents/{documentId}/versions","DocumentVersionPage","/api/v1/document-versions/{versionId}","DocumentVersionDetailsView",
                "/api/v1/document-versions/{versionId}/evidence","DocumentEvidenceView").entrySet()) {
            var actual=runtime.path("paths").path(entry.getKey()).path("get");var expected=spec.path("paths").path(entry.getKey()).path("get");
            assertThat(actual.path("operationId")).isEqualTo(expected.path("operationId"));
            assertThat(actual.path("responses").propertyNames()).containsExactlyInAnyOrderElementsOf(expected.path("responses").propertyNames());
            for(String status:List.of("200","304")) if(expected.path("responses").has(status))
                assertThat(actual.path("responses").path(status).path("headers").propertyNames())
                    .containsExactlyInAnyOrderElementsOf(expected.path("responses").path(status).path("headers").propertyNames());
            var error=resolve(runtime,actual.path("responses").path("400").path("content").path("application/problem+json").path("schema"));
            var expectedError=spec.path("components").path("schemas").path("DocumentReadProblem");
            shape(runtime,error,expectedError);
            assertThat(error.path("properties").path("code").path("enum")).isEqualTo(expectedError.path("properties").path("code").path("enum"));
            var envelope=resolve(runtime,actual.path("responses").path("200").path("content").path("application/json").path("schema"));
            assertThat(envelope.path("properties").propertyNames()).containsExactlyInAnyOrder("code","message","data");
            var view=resolve(runtime,envelope.path("properties").path("data"));
            shape(runtime,view,spec.path("components").path("schemas").path(entry.getValue()));
            if(entry.getValue().equals("DocumentVersionPage")) shape(runtime,resolve(runtime,view.path("properties").path("items").path("items")),spec.path("components").path("schemas").path("DocumentVersionSummary"));
            if(entry.getValue().equals("DocumentSummaryList")) {
                shape(runtime,resolve(runtime,view.path("properties").path("items").path("items")),spec.path("components").path("schemas").path("DocumentDetailsView"));
                for (var parameter : expected.path("parameters")) {
                    String name = parameter.path("name").asString();
                    var runtimeParameter = actual.path("parameters").values().stream()
                            .filter(p -> name.equals(p.path("name").asString())).findFirst().orElseThrow();
                    assertThat(runtimeParameter.path("schema")).isEqualTo(parameter.path("schema"));
                }
            }
            if (entry.getValue().equals("DocumentEvidenceView")) {
                var schemas = spec.path("components").path("schemas");
                shape(runtime, resolve(runtime, view.path("properties").path("evidence").path("items")),
                        schemas.path("ReviewContextEvidence"));
                shape(runtime, resolve(runtime, view.path("properties").path("sourceBinding")),
                        schemas.path("SourceBinding"));
                assertThat(view.path("required").values()).containsExactlyInAnyOrderElementsOf(
                        schemas.path("DocumentEvidenceView").path("required").values());
                for (String status : List.of("401", "405")) {
                    assertThat(actual.path("responses").path(status).path("headers").propertyNames())
                            .containsExactlyInAnyOrderElementsOf(expected.path("responses").path(status).path("headers").propertyNames());
                }
                for (var parameter : expected.path("parameters")) {
                    String name = parameter.path("name").asString();
                    var runtimeParameter = actual.path("parameters").values().stream()
                            .filter(p -> name.equals(p.path("name").asString())).findFirst().orElseThrow();
                    assertThat(runtimeParameter.path("schema")).isEqualTo(parameter.path("schema"));
                }
            }
        }
        assertThat(spec.path("paths").path("/api/v1/documents/{documentId}/versions").has("post")).isTrue();
    }
    private JsonNode resolve(JsonNode document,JsonNode schema) {
        while(schema.has("$ref")) schema=document.at(schema.path("$ref").asString().substring(1));
        return schema;
    }
    private void shape(JsonNode document,JsonNode actual,JsonNode expected) {
        assertThat(actual.path("properties").propertyNames()).containsExactlyInAnyOrderElementsOf(expected.path("properties").propertyNames());
        for(var prop:expected.path("properties").properties()) {
            var field=resolve(document,actual.path("properties").path(prop.getKey()));
            for(String attr:List.of("type","format","nullable")) if(prop.getValue().has(attr))
                assertThat(field.path(attr)).as(prop.getKey()+"."+attr).isEqualTo(prop.getValue().path(attr));
        }
    }
}
