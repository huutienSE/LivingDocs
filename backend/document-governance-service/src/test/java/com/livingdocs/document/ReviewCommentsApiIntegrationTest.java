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
class ReviewCommentsApiIntegrationTest extends PostgresTestSupport {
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
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/document-versions/" + version + "/review-comments"))
                .header("Authorization", "Bearer " + token).header("X-Correlation-ID", "liv147-test").GET().build(), HttpResponse.BodyHandlers.ofString());
    }
    private String path(UUID version) { return "/api/v1/document-versions/" + version + "/review-comments"; }
    private HttpResponse<String> get(Fixture f) throws Exception { return send(path(f.version()), tokenFor(f), Map.of()); }
    private HttpResponse<String> send(String path, String token, Map<String,String> headers) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("X-Correlation-ID", "liv147-test");
        if (token != null) request.header("Authorization", "Bearer " + token);
        headers.forEach(request::header);
        return http.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }
    private JsonNode data(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(response.headers().firstValue("X-Correlation-ID")).contains("liv147-test");
        var body = json.readTree(response.body()); assertThat(body.path("code").asString()).isEqualTo("REVIEW_COMMENTS_LOADED");
        return body.path("data");
    }
    private void problem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/problem+json");
        var body = json.readTree(response.body()); assertThat(body.path("code").asString()).isEqualTo(code);
        assertThat(body.path("correlationId").asString()).isEqualTo("liv147-test");
        if (status == 403) assertThat(body.path("detail").asString().toLowerCase(Locale.ROOT)).doesNotContain("staff");
        if (status == 401) assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer");
    }
    static UUID seed(Fixture f, String section, String message, Instant time) throws Exception {
        UUID id=UUID.randomUUID();
        execute("INSERT INTO document.review_comments(review_comment_id,tenant_id,document_version_id,actor_identity_id,section_ref,message,created_at) VALUES (?,?,?,?,?,?,?)",
                id,f.tenant(),f.version(),f.actor(),section,message,java.sql.Timestamp.from(time));
        return id;
    }
    private Object fingerprint(Fixture f) throws Exception {
        return scalar("SELECT revision::text||':'||(SELECT count(*) FROM document.review_comments)||':'||(SELECT count(*) FROM document.document_audits)||':'||(SELECT count(*) FROM document.review_decisions)||':'||(SELECT count(*) FROM document.submit_requests)||':'||(SELECT count(*) FROM document.content_revisions) FROM document.document_versions WHERE document_version_id=?",f.version());
    }
    @Test void emptyVersionReturnsConcreteEmptyList() throws Exception {
        var f=readable();var d=data(get(f));
        assertThat(d.path("versionId").asString()).isEqualTo(f.version().toString());
        assertThat(d.path("page").asInt()).isZero();assertThat(d.path("size").asInt()).isEqualTo(20);
        assertThat(d.path("totalElements").asLong()).isZero();assertThat(d.path("items").size()).isZero();
    }
    @Test void readsExactPersistedFieldsAcrossRoundsWithoutWritesOrFreshCalls() throws Exception {
        var f=readable();var other=readable();Instant time=Instant.parse("2026-01-01T00:00:00Z");
        UUID id=seed(f,"sec:auth/v1","Please clarify error handling",time);
        seed(f,null,"General feedback",time.plusSeconds(1));seed(other,"sec:auth/v1","Foreign secret",time);
        Object before=fingerprint(f);int fresh=ReviewAuthorityTestServer.FRESH_CALLS.getOrDefault(f.actor(),0);
        var response=get(f);var d=data(response);assertThat(d.path("totalElements").asLong()).isEqualTo(2);
        var item=d.path("items").get(0);
        assertThat(item.path("id").asString()).isEqualTo(id.toString());
        assertThat(item.path("actorIdentityId").asString()).isEqualTo(f.actor().toString());
        assertThat(item.path("versionId").asString()).isEqualTo(f.version().toString());
        assertThat(item.path("sectionRef").asString()).isEqualTo("sec:auth/v1");
        assertThat(item.path("message").asString()).isEqualTo("Please clarify error handling");
        assertThat(Instant.parse(item.path("createdAt").asString())).isEqualTo(time);
        assertThat(d.path("items").get(1).path("sectionRef").isNull()).isTrue();
        assertThat(response.body()).doesNotContain("Foreign secret","tenantId","commentType","anchorValid","authorization");
        assertThat(fingerprint(f)).isEqualTo(before);assertThat(ReviewAuthorityTestServer.FRESH_CALLS.getOrDefault(f.actor(),0)).isEqualTo(fresh);
        assertThat(ReviewAuthorityTestServer.CORRELATIONS.get(f.actor())).isEqualTo("liv147-test");
    }
    @Test void contentChangesNeverSilentlyRemapOrDropHistoricalAnchors() throws Exception {
        var f=readable();seed(f,"legacy-heading-that-will-disappear","Keep the historical reference",Instant.now());
        String before=get(f).body();
        execute("INSERT INTO document.content_revisions(tenant_id,document_version_id,revision_no,content_ref,editor_identity_id,content_text,content_format) VALUES (?,?,2,'test://changed',?,'# Different heading','MARKDOWN')",f.tenant(),f.version(),f.actor());
        execute("UPDATE document.document_versions SET revision=revision+1 WHERE document_version_id=?",f.version());
        var after=get(f);data(after);assertThat(after.body()).isEqualTo(before);
    }
    @Test void stablePagingUsesIdTieBreakAndNeverIncludesAnotherVersion() throws Exception {
        var f=readable();Instant at=Instant.parse("2026-01-01T00:00:00Z");var expected=new ArrayList<String>();
        for(int i=0;i<5;i++)expected.add(seed(f,"same-section","Comment "+i,at).toString());
        UUID other=UUID.randomUUID();execute("INSERT INTO document.document_versions(document_version_id,tenant_id,document_id,version_no,state,creator_actor_ref) VALUES (?,?,?,2,'DRAFT','test')",other,f.tenant(),f.document());
        execute("INSERT INTO document.review_comments(tenant_id,document_version_id,actor_identity_id,message) VALUES (?,?,?,'Other version')",f.tenant(),other,f.actor());
        expected.sort(String::compareTo);var ids=new ArrayList<String>();
        for(int i=0;i<3;i++) {var page=data(send(path(f.version())+"?page="+i+"&size=2",tokenFor(f),Map.of()));
            assertThat(page.path("totalElements").asLong()).isEqualTo(5);page.path("items").forEach(n->ids.add(n.path("id").asString()));}
        assertThat(ids).containsExactlyElementsOf(expected);assertThat(new HashSet<>(ids)).hasSize(5);
        assertThat(data(send(path(f.version())+"?page=3&size=2",tokenFor(f),Map.of())).path("items").size()).isZero();
    }
    @Test void requiresReadPermissionWithoutImposingStaffRole() throws Exception {
        var f=readable();seed(f,null,"Scoped",Instant.now());
        for(String role:List.of("STAFF","DEVELOPER","MANAGER","TECHNICAL_LEAD")) {
            grant(f,f.tenant(),f.workspace(),List.of(role),List.of("DOCUMENT_READ","WORKSPACE_VIEW"),List.of(f.repository()));data(get(f));}
        for(var perms:List.of(List.of("DOCUMENT_READ"),List.of("WORKSPACE_VIEW"),List.of("DOCUMENT_STAFF_REVIEW"))) {
            grant(f,f.tenant(),f.workspace(),List.of("STAFF"),perms,List.of(f.repository()));problem(get(f),403,"REVIEW_FORBIDDEN");}
    }
    @Test void permissionCannotBeCombinedAcrossWorkspaceGrants() throws Exception {
        var f=readable();
        ReviewAuthorityTestServer.CONTEXTS.put(f.actor(),ReviewAuthorityTestServer.context(f.actor(),f.tenant(),List.of(
            ReviewAuthorityTestServer.grant(f.workspace(),List.of("STAFF"),List.of("DOCUMENT_READ"),List.of(f.repository())),
            ReviewAuthorityTestServer.grant(UUID.randomUUID(),List.of("STAFF"),List.of("WORKSPACE_VIEW"),List.of(f.repository())))));
        problem(get(f),403,"REVIEW_FORBIDDEN");
    }
    @Test void absentAndForeignTenantWorkspaceRepositoryHaveSame404() throws Exception {
        var f=readable();seed(f,"section","Do not leak",Instant.now());
        problem(send(path(UUID.randomUUID()),tokenFor(f),Map.of()),404,"DOCUMENT_VERSION_NOT_FOUND");
        for(var scope:List.of(new UUID[]{UUID.randomUUID(),f.workspace(),f.repository()},new UUID[]{f.tenant(),UUID.randomUUID(),f.repository()},new UUID[]{f.tenant(),f.workspace(),UUID.randomUUID()})) {
            grant(f,scope[0],scope[1],List.of("DEVELOPER"),List.of("DOCUMENT_READ","WORKSPACE_VIEW"),List.of(scope[2]));problem(get(f),404,"DOCUMENT_VERSION_NOT_FOUND");}
    }
    @Test void repositoryFreeVersionStillChecksWorkspace() throws Exception {
        var f=readable();execute("UPDATE document.documents SET repository_connection_id=NULL WHERE document_id=?",f.document());
        grant(f,f.tenant(),f.workspace(),List.of("DEVELOPER"),List.of("DOCUMENT_READ","WORKSPACE_VIEW"),List.of());data(get(f));
        grant(f,f.tenant(),UUID.randomUUID(),List.of("DEVELOPER"),List.of("DOCUMENT_READ","WORKSPACE_VIEW"),List.of());problem(get(f),404,"DOCUMENT_VERSION_NOT_FOUND");
    }
    @Test void rejectsInvalidQueryAndUnsupportedMediaOrMethod() throws Exception {
        var f=readable();
        for(String q:List.of("page=-1","size=0","size=101","page=2147483647&size=100","page=x","size=","page=0&page=1","sectionRef=x","tenantId=x","sort=desc"))
            problem(send(path(f.version())+"?"+q,tokenFor(f),Map.of()),400,"INVALID_REQUEST");
        problem(send("/api/v1/document-versions/not-a-uuid/review-comments",tokenFor(f),Map.of()),400,"INVALID_REQUEST");
        problem(send(path(f.version()),tokenFor(f),Map.of("Accept","application/xml")),406,"NOT_ACCEPTABLE");
        var unsupported=http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path(f.version()))).header("Authorization","Bearer "+tokenFor(f)).header("X-Correlation-ID","liv147-test").PUT(HttpRequest.BodyPublishers.ofString("{}")).build(),HttpResponse.BodyHandlers.ofString());
        problem(unsupported,405,"METHOD_NOT_ALLOWED");assertThat(unsupported.headers().firstValue("Allow").orElseThrow()).contains("GET");
    }
    @Test void jwtAndMalformedOrUnavailableAuthorityFailClosed() throws Exception {
        var f=readable();problem(send(path(f.version()),null,Map.of()),401,"UNAUTHENTICATED");problem(send(path(f.version()),tokenFor(f)+"x",Map.of()),401,"UNAUTHENTICATED");
        for(int status:List.of(401,403,503)) {ReviewAuthorityTestServer.STATUSES.put(f.actor(),status);problem(get(f),status,status==401?"UNAUTHENTICATED":status==403?"REVIEW_FORBIDDEN":"AUTHORIZATION_UNAVAILABLE");}
        ReviewAuthorityTestServer.STATUSES.remove(f.actor());ReviewAuthorityTestServer.CONTEXTS.put(f.actor(),Map.of("identityId",UUID.randomUUID()));problem(get(f),503,"AUTHORIZATION_UNAVAILABLE");
    }
    @Test void pooledReadsAndDatabaseRoleEnforceTenantIsolation() throws Exception {
        var a=readable();var b=readable();seed(a,null,"A",Instant.now());UUID secret=seed(b,null,"B",Instant.now());
        for(var f:List.of(a,b,a)) assertThat(data(get(f)).path("versionId").asString()).isEqualTo(f.version().toString());
        try(var c=DriverManager.getConnection(databaseUrl(),"ld_s04_app",runtimePassword())) {c.setAutoCommit(false);
            try(var s=c.prepareStatement("SELECT set_config('app.tenant_id',?,true)")){s.setString(1,a.tenant().toString());s.execute();}
            try(var s=c.prepareStatement("SELECT count(*) FROM document.review_comments WHERE review_comment_id=?")){s.setObject(1,secret);try(var rows=s.executeQuery()){rows.next();assertThat(rows.getLong(1)).isZero();}}c.rollback();}
    }
    @Test void queryTimeoutReturnsSanitizedProblemAndRecovers() throws Exception {
        var f=readable();
        try(var c=admin()){c.setAutoCommit(false);try(var s=c.createStatement()) {s.execute("LOCK TABLE document.review_comments IN ACCESS EXCLUSIVE MODE");
            var r=get(f);problem(r,500,"PERSISTENCE_ERROR");assertThat(r.body()).doesNotContain("SELECT","statement timeout","tenant_id");}finally{c.rollback();}}
        data(get(f));
    }
    @Test void runtimeOpenApiMatchesConcreteCanonicalCommentSchemas() throws Exception {
        var f=readable();var actual=json.readTree(send("/v3/api-docs",tokenFor(f),Map.of()).body());
        var options=new org.yaml.snakeyaml.LoaderOptions();options.setMaxAliasesForCollections(1000);
        var expected=json.readTree(json.writeValueAsString(new org.yaml.snakeyaml.Yaml(options).load(java.nio.file.Files.readString(java.nio.file.Path.of("../../contracts/openapi/s04-document.yaml")))));
        String path="/api/v1/document-versions/{versionId}/review-comments";
        var op=actual.path("paths").path(path).path("get");var contract=expected.path("paths").path(path).path("get");
        assertThat(op.path("operationId").asString()).isEqualTo("api117_get");
        assertThat(op.path("responses").propertyNames()).containsExactlyInAnyOrderElementsOf(contract.path("responses").propertyNames());
        var parameters=new HashSet<String>();op.path("parameters").forEach(p->parameters.add(p.path("name").asString()));assertThat(parameters).containsExactlyInAnyOrder("versionId","page","size");
        for(String status:List.of("200","401","405"))assertThat(op.path("responses").path(status).path("headers").propertyNames()).containsExactlyInAnyOrderElementsOf(contract.path("responses").path(status).path("headers").propertyNames());
        var envelope=resolve(actual,op.path("responses").path("200").path("content").path("application/json").path("schema"));
        shape(actual,envelope,expected.path("components").path("schemas").path("ReviewCommentListApiResponse"));
        var view=resolve(actual,envelope.path("properties").path("data"));shape(actual,view,expected.path("components").path("schemas").path("ReviewCommentList"));
        shape(actual,resolve(actual,view.path("properties").path("items").path("items")),expected.path("components").path("schemas").path("ReviewCommentView"));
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
