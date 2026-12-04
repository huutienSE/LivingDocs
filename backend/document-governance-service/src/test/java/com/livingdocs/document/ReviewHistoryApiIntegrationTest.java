package com.livingdocs.document;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.*;
import java.net.URI;
import java.net.http.*;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static com.livingdocs.document.ReviewApiIntegrationTest.*;
import static org.assertj.core.api.Assertions.*;

/** PostgreSQL/RLS is real; JWT/038/039/source adapters here are test-only. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"springdoc.api-docs.enabled=true", "spring.datasource.hikari.maximum-pool-size=1"})
@Import(ReviewSourceValidationTestConfiguration.class)
class ReviewHistoryApiIntegrationTest extends PostgresTestSupport {
    @LocalServerPort int port;
    private final JsonMapper json = new JsonMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    @DynamicPropertySource static void authority(DynamicPropertyRegistry registry) {
        registry.add("spring.config.import", () -> "");
        registry.add("livingdocs.submit.access-context-uri", ReviewAuthorityTestServer::uri);
        registry.add("livingdocs.submit.allow-insecure-http", () -> true);
    }
    static Fixture readable() throws Exception {
        var f = fixture(); grant(f, f.tenant(), f.workspace(), List.of("DEVELOPER"), List.of("DOCUMENT_READ", "WORKSPACE_VIEW"), List.of(f.repository()));
        return f;
    }
    static void grant(Fixture f, UUID tenant, UUID workspace, List<String> roles, List<String> permissions, List<UUID> repos) {
        ReviewAuthorityTestServer.CONTEXTS.put(f.actor(), ReviewAuthorityTestServer.context(f.actor(), tenant,
                List.of(ReviewAuthorityTestServer.grant(workspace, roles, permissions, repos))));
    }
    static String tokenFor(Fixture f) throws Exception {
        var claims = new JWTClaimsSet.Builder().subject(f.actor().toString()).issuer(ISSUER).audience("s04-test")
                .issueTime(Date.from(Instant.now().minusSeconds(5))).expirationTime(Date.from(Instant.now().plusSeconds(300))).build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(KEY)); return jwt.serialize();
    }
    static HttpResponse<String> getAt(int port, UUID version, String token) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/document-versions/" + version + "/review-history"))
                .header("Authorization", "Bearer " + token).header("X-Correlation-ID", "liv146-test").GET().build(), HttpResponse.BodyHandlers.ofString());
    }
    private String path(UUID version) { return "/api/v1/document-versions/" + version + "/review-history"; }
    private HttpResponse<String> get(Fixture f) throws Exception { return send(path(f.version()), tokenFor(f), Map.of()); }
    private HttpResponse<String> send(String path, String token, Map<String,String> headers) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("X-Correlation-ID", "liv146-test");
        if (token != null) request.header("Authorization", "Bearer " + token);
        headers.forEach(request::header);
        return http.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }
    private JsonNode data(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(response.headers().firstValue("X-Correlation-ID")).contains("liv146-test");
        var body = json.readTree(response.body()); assertThat(body.path("code").asString()).isEqualTo("REVIEW_HISTORY_LOADED");
        return body.path("data");
    }
    private void problem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/problem+json");
        var body = json.readTree(response.body()); assertThat(body.path("code").asString()).isEqualTo(code);
        assertThat(body.path("correlationId").asString()).isEqualTo("liv146-test");
        if (status == 403) assertThat(body.path("detail").asString().toLowerCase(Locale.ROOT)).doesNotContain("staff");
        if (status == 401) assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer");
    }
    private void mutate(Fixture f, String suffix, String body, long revision, String key) throws Exception {
        var response = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/document-versions/" + f.version() + suffix))
                .header("Authorization", "Bearer " + tokenFor(f)).header("Content-Type", "application/json")
                .header("If-Match", "\"" + f.version() + ":revision-" + revision + "\"").header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    }
    private void audit(Fixture f, UUID id, Instant at, String metadata) throws Exception {
        execute("INSERT INTO document.document_audits(document_audit_id,tenant_id,document_id,document_version_id,workspace_id,repository_connection_id,actor_ref,action,new_state,metadata,occurred_at) VALUES (?,?,?,?,?,?,?,'HUMAN_EDIT','DRAFT',?::jsonb,?)",
                id,f.tenant(),f.document(),f.version(),f.workspace(),f.repository(),f.actor().toString(),metadata,java.sql.Timestamp.from(at));
    }

    @Test void emptyHistoryStillReturnsCurrentWorkflowStatus() throws Exception {
        var f = readable(); UUID empty = UUID.randomUUID();
        execute("INSERT INTO document.document_versions(document_version_id,tenant_id,document_id,version_no,state,creator_actor_ref) VALUES (?,?,?,2,'DRAFT','test')",empty,f.tenant(),f.document());
        var body = data(send(path(empty),tokenFor(f),Map.of()));
        assertThat(body.path("versionId").asString()).isEqualTo(empty.toString());
        assertThat(body.path("state").asString()).isEqualTo("DRAFT"); assertThat(body.path("reviewStage").isNull()).isTrue();
        assertThat(body.path("revision").asLong()).isZero(); assertThat(body.path("totalElements").asLong()).isZero();
        assertThat(body.path("items").isArray()).isTrue(); assertThat(body.path("items").size()).isZero();
    }

    @Test void tracesRealSubmitReturnResubmitAndPassWithoutDuplicateDecisionsOrGetWrites() throws Exception {
        var f = readable();
        grant(f,f.tenant(),f.workspace(),List.of("STAFF","DEVELOPER"),List.of("DOCUMENT_READ","WORKSPACE_VIEW","DOCUMENT_AUTHOR","DOCUMENT_STAFF_REVIEW"),List.of(f.repository()));
        execute("UPDATE document.document_versions SET state='DRAFT',review_stage=NULL,source_target_kind='TRACKED_BRANCH',source_target_ref='refs/heads/main',source_config_revision='1',source_captured_at=now() WHERE document_version_id=?",f.version());
        mutate(f,"/submit","{\"note\":\"First submission\"}",0,"first-submit");
        mutate(f,"/staff-decisions","{\"decision\":\"RETURN_FOR_REVISION\",\"feedback\":\"Fix references\"}",1,"first-return");
        mutate(f,"/submit","{\"note\":\"References fixed\"}",2,"second-submit");
        mutate(f,"/staff-decisions","{\"decision\":\"PASS\",\"evidenceRefs\":[\""+f.evidence()+"\"]}",3,"second-pass");
        int fresh = ReviewAuthorityTestServer.FRESH_CALLS.getOrDefault(f.actor(),0);
        var body = data(get(f)); assertThat(body.path("revision").asLong()).isEqualTo(4);
        assertThat(body.path("reviewStage").asString()).isEqualTo("MANAGER_APPROVAL");
        assertThat(body.path("totalElements").asLong()).isEqualTo(5);
        var actions = new ArrayList<String>(); var rounds = new ArrayList<Integer>();
        for (var item : body.path("items")) {
            actions.add(item.path("action").asString());
            assertThat(item.path("actorRef").asString()).isEqualTo(f.actor().toString());
            if (!item.path("reviewRound").isNull()) rounds.add(item.path("reviewRound").asInt());
            if (item.path("decision").asString("").equals("RETURN_FOR_REVISION")) {
                assertThat(item.path("feedback").asString()).isEqualTo("Fix references");
                assertThat(item.path("previousRevision").asLong()).isEqualTo(1); assertThat(item.path("newRevision").asLong()).isEqualTo(2);
                assertThat(item.path("previousReviewStage").asString()).isEqualTo("STAFF_REVIEW");
            }
        }
        assertThat(actions).containsExactly("CONTENT_REVISION_CREATED","DOCUMENT_SUBMITTED","STAFF_REVIEW_RETURN_FOR_REVISION","DOCUMENT_SUBMITTED","STAFF_REVIEW_PASS");
        assertThat(rounds).containsExactly(1,2);
        assertThat(ReviewAuthorityTestServer.FRESH_CALLS.get(f.actor())).isEqualTo(fresh);
        assertThat(ReviewAuthorityTestServer.CORRELATIONS.get(f.actor())).isEqualTo("liv146-test");
        assertThat(scalar("SELECT count(*) FROM document.document_audits WHERE document_version_id=?",f.version())).isEqualTo(4L);
        assertThat(scalar("SELECT count(*) FROM document.review_decisions WHERE document_version_id=?",f.version())).isEqualTo(2L);
    }

    @Test void stablePagingAcrossTimestampTiesAndCrossSourceUuidCollisions() throws Exception {
        var f = readable(); Instant at = Instant.parse("2026-01-01T00:00:00Z"); UUID shared = UUID.randomUUID();
        execute("UPDATE document.content_revisions SET content_revision_id=?,created_at=? WHERE document_version_id=?",shared,java.sql.Timestamp.from(at),f.version());
        for (UUID id : List.of(shared,UUID.randomUUID(),UUID.randomUUID())) audit(f,id,at,"{}");
        var ids = new ArrayList<String>();
        for (int i=0;i<4;i++) {
            var page = data(send(path(f.version())+"?page="+i+"&size=1",tokenFor(f),Map.of()));
            assertThat(page.path("totalElements").asLong()).isEqualTo(4); assertThat(page.path("items").size()).isEqualTo(1);
            ids.add(page.path("items").get(0).path("id").asString());
        }
        assertThat(new HashSet<>(ids)).hasSize(4);
        var all=data(get(f)); var repeated=new ArrayList<String>();all.path("items").forEach(item->repeated.add(item.path("id").asString()));
        assertThat(repeated).containsExactlyElementsOf(ids);
        assertThat(ids).contains("AUDIT:"+shared,"CONTENT_REVISION:"+shared);
        assertThat(data(send(path(f.version())+"?page=4&size=1",tokenFor(f),Map.of())).path("items").size()).isZero();
    }

    @Test void unlinkedLegacyDecisionIsVisibleButForeignDecisionMetadataCannotLeak() throws Exception {
        var f=readable();var foreign=readable();UUID decision=UUID.randomUUID(),secret=UUID.randomUUID();
        execute("INSERT INTO document.review_decisions(review_decision_id,tenant_id,document_version_id,reviewer_identity_id,decision,reason,round_no) VALUES (?,?,?,?,'RETURN_FOR_REVISION','Legacy feedback',1),(?,?,?,?,'RETURN_FOR_REVISION','Foreign secret',1)",decision,f.tenant(),f.version(),f.actor(),secret,foreign.tenant(),foreign.version(),foreign.actor());
        audit(f,UUID.randomUUID(),Instant.now(),"{\"decisionId\":\""+secret+"\",\"authorization\":{\"private\":\"do-not-expose\"},\"previousReviewStage\":\"INVALID\",\"newRevision\":-3}");
        var response=get(f);var body=data(response);
        assertThat(response.body()).doesNotContain("Foreign secret","do-not-expose","authorization","metadataJson");
        assertThat(body.path("totalElements").asLong()).isEqualTo(3);
        var legacy=new ArrayList<JsonNode>(); body.path("items").forEach(item->{if(item.path("origin").asString().equals("REVIEW_DECISION"))legacy.add(item);});
        assertThat(legacy).hasSize(1);assertThat(legacy.get(0).path("feedback").asString()).isEqualTo("Legacy feedback");
        assertThat(legacy.get(0).path("previousRevision").isNull()).isTrue();assertThat(legacy.get(0).path("newState").isNull()).isTrue();
    }

    @Test void documentScopeRequiresReadPermissionsTogetherButDoesNotRequireStaffRole() throws Exception {
        var f=readable();
        for(String role:List.of("DEVELOPER","MANAGER","TECHNICAL_LEAD")) {
            grant(f,f.tenant(),f.workspace(),List.of(role),List.of("DOCUMENT_READ","WORKSPACE_VIEW"),List.of(f.repository()));data(get(f));
        }
        for(var permissions:List.of(List.of("DOCUMENT_READ"),List.of("WORKSPACE_VIEW"),List.of("DOCUMENT_STAFF_REVIEW"))) {
            grant(f,f.tenant(),f.workspace(),List.of("STAFF"),permissions,List.of(f.repository()));problem(get(f),403,"REVIEW_FORBIDDEN");
        }
        ReviewAuthorityTestServer.CONTEXTS.put(f.actor(),ReviewAuthorityTestServer.context(f.actor(),f.tenant(),List.of(
                ReviewAuthorityTestServer.grant(f.workspace(),List.of("DEVELOPER"),List.of("DOCUMENT_READ"),List.of(f.repository())),
                ReviewAuthorityTestServer.grant(f.workspace(),List.of("DEVELOPER"),List.of("WORKSPACE_VIEW"),List.of(f.repository())))));
        // API-038 declares one grant per workspace; duplicated workspace grants are malformed authority.
        problem(get(f),503,"AUTHORIZATION_UNAVAILABLE");
    }

    @Test void foreignTenantWorkspaceRepositoryAndAbsentVersionReturnSame404() throws Exception {
        var f=readable();problem(send(path(UUID.randomUUID()),tokenFor(f),Map.of()),404,"DOCUMENT_VERSION_NOT_FOUND");
        for(var s:List.of(new UUID[]{UUID.randomUUID(),f.workspace(),f.repository()},new UUID[]{f.tenant(),UUID.randomUUID(),f.repository()},new UUID[]{f.tenant(),f.workspace(),UUID.randomUUID()})) {
            grant(f,s[0],s[1],List.of("DEVELOPER"),List.of("DOCUMENT_READ","WORKSPACE_VIEW"),List.of(s[2]));problem(get(f),404,"DOCUMENT_VERSION_NOT_FOUND");
        }
    }
    @Test void repositoryFreeVersionStillRequiresWorkspaceAccess() throws Exception {
        var f=readable();execute("UPDATE document.documents SET repository_connection_id=NULL WHERE document_id=?",f.document());
        grant(f,f.tenant(),f.workspace(),List.of("DEVELOPER"),List.of("DOCUMENT_READ","WORKSPACE_VIEW"),List.of());data(get(f));
        grant(f,f.tenant(),UUID.randomUUID(),List.of("DEVELOPER"),List.of("DOCUMENT_READ","WORKSPACE_VIEW"),List.of());problem(get(f),404,"DOCUMENT_VERSION_NOT_FOUND");
    }
    @Test void invalidQueryValuesAndUnsupportedFiltersAreRejected() throws Exception {
        var f=readable();
        for(String query:List.of("page=-1","size=0","size=101","page=2147483647&size=100","size=x","page=","page=0&page=1","tenantId="+f.tenant(),"sort=DESC"))
            problem(send(path(f.version())+"?"+query,tokenFor(f),Map.of()),400,"INVALID_REQUEST");
        problem(send("/api/v1/document-versions/not-a-uuid/review-history",tokenFor(f),Map.of()),400,"INVALID_REQUEST");
    }
    @Test void jwtAndUpstreamAuthorityFailClosed() throws Exception {
        var f=readable();problem(send(path(f.version()),null,Map.of()),401,"UNAUTHENTICATED");
        problem(send(path(f.version()),tokenFor(f)+"x",Map.of()),401,"UNAUTHENTICATED");
        for(int status:List.of(401,403,503)) {
            ReviewAuthorityTestServer.STATUSES.put(f.actor(),status);problem(get(f),status,status==401?"UNAUTHENTICATED":status==403?"REVIEW_FORBIDDEN":"AUTHORIZATION_UNAVAILABLE");
        }
        ReviewAuthorityTestServer.STATUSES.remove(f.actor());ReviewAuthorityTestServer.CONTEXTS.put(f.actor(),Map.of("identityId",UUID.randomUUID()));
        problem(get(f),503,"AUTHORIZATION_UNAVAILABLE");
    }
    @Test void viewUsesInvokerRlsAndPoolDoesNotLeakTenant() throws Exception {
        var a=readable();var b=readable();
        for(var f:List.of(a,b,a)) assertThat(data(get(f)).path("versionId").asString()).isEqualTo(f.version().toString());
        try(var c=DriverManager.getConnection(databaseUrl(),"ld_s04_app",runtimePassword())) {
            c.setAutoCommit(false);
            try(var s=c.prepareStatement("SELECT set_config('app.tenant_id',?,true)")){s.setString(1,a.tenant().toString());s.execute();}
            try(var s=c.prepareStatement("SELECT count(*) FROM document.review_history WHERE tenant_id=?")) {
                s.setObject(1,b.tenant());try(var rows=s.executeQuery()){assertThat(rows.next()).isTrue();assertThat(rows.getLong(1)).isZero();}
            }
            c.rollback();
        }
        assertThat(scalar("SELECT reloptions::text FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='document' AND c.relname='review_history'")).asString().contains("security_invoker=true");
    }
    @Test void databaseTimeoutIsSanitizedAndNextReadRecovers() throws Exception {
        var f=readable();
        try(var c=admin()){c.setAutoCommit(false);try(var s=c.createStatement()) {
            s.execute("LOCK TABLE document.document_audits IN ACCESS EXCLUSIVE MODE");
            var response=get(f);problem(response,500,"PERSISTENCE_ERROR");assertThat(response.body()).doesNotContain("SELECT","statement timeout","tenant_id");
        }finally{c.rollback();}}
        data(get(f));
    }
    @Test void unsupportedMethodAndAcceptUseProblemContract() throws Exception {
        var f=readable();
        var response=http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path(f.version())))
                .header("Authorization","Bearer "+tokenFor(f)).header("X-Correlation-ID","liv146-test")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),HttpResponse.BodyHandlers.ofString());
        problem(response,405,"METHOD_NOT_ALLOWED");assertThat(response.headers().firstValue("Allow").orElseThrow()).contains("GET");
        problem(send(path(f.version()),tokenFor(f),Map.of("Accept","application/xml")),406,"NOT_ACCEPTABLE");
    }

    @Test void runtimeOpenApiMatchesConcreteCanonicalHistorySchemas() throws Exception {
        var f=readable();var actual=json.readTree(send("/v3/api-docs",tokenFor(f),Map.of()).body());
        var options=new org.yaml.snakeyaml.LoaderOptions();options.setMaxAliasesForCollections(1000);
        var expected=json.readTree(json.writeValueAsString(new org.yaml.snakeyaml.Yaml(options).load(java.nio.file.Files.readString(java.nio.file.Path.of("../../contracts/openapi/s04-document.yaml")))));
        String path="/api/v1/document-versions/{versionId}/review-history";
        var op=actual.path("paths").path(path).path("get");var contract=expected.path("paths").path(path).path("get");
        assertThat(op.path("operationId").asString()).isEqualTo("api121_get");
        assertThat(op.path("responses").propertyNames()).containsExactlyInAnyOrderElementsOf(contract.path("responses").propertyNames());
        var parameters=new HashSet<String>();op.path("parameters").forEach(p->parameters.add(p.path("name").asString()));assertThat(parameters).containsExactlyInAnyOrder("versionId","page","size");
        for(String status:List.of("200","401","405"))assertThat(op.path("responses").path(status).path("headers").propertyNames()).containsExactlyInAnyOrderElementsOf(contract.path("responses").path(status).path("headers").propertyNames());
        var envelope=resolve(actual,op.path("responses").path("200").path("content").path("application/json").path("schema"));
        shape(actual,envelope,expected.path("components").path("schemas").path("ReviewHistoryApiResponse"));
        var view=resolve(actual,envelope.path("properties").path("data"));shape(actual,view,expected.path("components").path("schemas").path("ReviewHistoryView"));
        shape(actual,resolve(actual,view.path("properties").path("items").path("items")),expected.path("components").path("schemas").path("ReviewHistoryItem"));
        for(String status:List.of("400","401","403","404","405","406","500","503"))assertThat(op.path("responses").path(status).path("content").propertyNames()).containsExactly("application/problem+json");
    }
    private JsonNode resolve(JsonNode document,JsonNode s){while(s.has("$ref"))s=document.at(s.path("$ref").asString().substring(1));return s;}
    private void shape(JsonNode document,JsonNode actual,JsonNode expected) {
        assertThat(actual.path("properties").propertyNames()).containsExactlyInAnyOrderElementsOf(expected.path("properties").propertyNames());
        var required=new HashSet<String>();actual.path("required").forEach(n->required.add(n.asString()));var exp=new HashSet<String>();expected.path("required").forEach(n->exp.add(n.asString()));assertThat(required).isEqualTo(exp);
        for(var property:expected.path("properties").properties()) {
            var field=resolve(document,actual.path("properties").path(property.getKey()));var baseline=property.getValue();
            for(String attr:List.of("type","format","minimum","nullable"))if(baseline.has(attr))assertThat(field.path(attr)).as(property.getKey()+"."+attr).isEqualTo(baseline.path(attr));
            if(baseline.has("enum")){var values=new HashSet<String>();field.path("enum").forEach(n->values.add(n.isNull()?null:n.asString()));var wanted=new HashSet<String>();baseline.path("enum").forEach(n->wanted.add(n.isNull()?null:n.asString()));assertThat(values).isEqualTo(wanted);}
        }
    }
}
