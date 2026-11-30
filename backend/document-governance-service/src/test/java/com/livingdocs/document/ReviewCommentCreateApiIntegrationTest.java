package com.livingdocs.document;

import java.net.URI;
import java.net.http.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static com.livingdocs.document.ReviewApiIntegrationTest.*;
import static com.livingdocs.document.ReviewCommentsApiIntegrationTest.*;
import static org.assertj.core.api.Assertions.*;

/** Real PostgreSQL/RLS/HTTP/transactions; JWT and S01 authority here are test fixtures. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties={"springdoc.api-docs.enabled=true","spring.datasource.hikari.maximum-pool-size=2"})
class ReviewCommentCreateApiIntegrationTest extends PostgresTestSupport {
    @LocalServerPort int port;
    private final JsonMapper json=new JsonMapper();
    static Fixture writer() throws Exception {
        var f=fixture(); grant(f,f.tenant(),f.workspace(),List.of("STAFF"),
                List.of("DOCUMENT_STAFF_REVIEW","DOCUMENT_READ","WORKSPACE_VIEW"),List.of(f.repository())); return f;
    }
    static HttpResponse<String> postAt(int port,UUID version,String token,String body) throws Exception {
        return postAt(port,version.toString(),token,body,Map.of());
    }
    static HttpResponse<String> postAt(int port,String version,String token,String body,Map<String,String> headers) throws Exception {
        var r=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/document-versions/"+version+"/review-comments"))
                .header("X-Correlation-ID","liv148-test");
        if(token!=null)r.header("Authorization","Bearer "+token);
        if(!headers.containsKey("Content-Type"))r.header("Content-Type","application/json");
        headers.forEach(r::header);
        return HttpClient.newHttpClient().send(r.POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
    }
    private HttpResponse<String> post(Fixture f,String body) throws Exception {return postAt(port,f.version(),tokenFor(f),body);}
    private void problem(HttpResponse<String> r,int status,String code){
        assertThat(r.statusCode()).as(r.body()).isEqualTo(status);
        assertThat(r.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/problem+json");
        var b=json.readTree(r.body());assertThat(b.path("code").asString()).isEqualTo(code);
        assertThat(b.path("correlationId").asString()).isEqualTo("liv148-test");
        assertThat(r.body()).doesNotContain("INSERT INTO","org.postgresql","test audit failure");
    }
    private JsonNode created(HttpResponse<String> r){
        assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
        assertThat(r.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(r.headers().firstValue("X-Correlation-ID")).contains("liv148-test");
        var b=json.readTree(r.body());assertThat(b.path("code").asString()).isEqualTo("REVIEW_COMMENT_CREATED");return b.path("data");
    }
    private Object counts(Fixture f) throws Exception {
        return scalar("SELECT revision::text||':'||(SELECT count(*) FROM document.review_comments WHERE document_version_id=?)||':'||(SELECT count(*) FROM document.document_audits WHERE document_version_id=?)||':'||(SELECT count(*) FROM document.review_decisions WHERE document_version_id=?)||':'||(SELECT count(*) FROM document.content_revisions WHERE document_version_id=?) FROM document.document_versions WHERE document_version_id=?",f.version(),f.version(),f.version(),f.version(),f.version());
    }
    @Test void createsFeedbackAndAuditThenReadsIdenticalActorTimeAndHistoricalSection() throws Exception {
        var f=writer();int fresh=ReviewAuthorityTestServer.FRESH_CALLS.getOrDefault(f.actor(),0);
        var before=Instant.now().minusSeconds(1);var d=created(post(f,"{\"sectionRef\":\"old:auth#v1\",\"message\":\"  Please change authentication\\nExample needed  \"}"));
        assertThat(d.propertyNames()).containsExactlyInAnyOrder("id","versionId","actorIdentityId","sectionRef","message","createdAt");
        assertThat(d.path("actorIdentityId").asString()).isEqualTo(f.actor().toString());
        assertThat(d.path("sectionRef").asString()).isEqualTo("old:auth#v1");
        assertThat(d.path("message").asString()).isEqualTo("  Please change authentication\nExample needed  ");
        assertThat(Instant.parse(d.path("createdAt").asString())).isBetween(before,Instant.now().plusSeconds(1));
        var read=getAt(port,f.version(),tokenFor(f));assertThat(read.statusCode()).as(read.body()).isEqualTo(200);
        assertThat(json.readTree(read.body()).path("data").path("items").get(0)).isEqualTo(d);
        assertThat(counts(f)).isEqualTo("0:1:1:0:1");
        assertThat(scalar("SELECT state||':'||review_stage FROM document.document_versions WHERE document_version_id=?",f.version())).isEqualTo("IN_REVIEW:STAFF_REVIEW");
        assertThat(scalar("SELECT action||':'||actor_ref||':'||previous_state||':'||new_state||':'||(metadata->>'commentId')||':'||(metadata->>'correlationId') FROM document.document_audits WHERE document_version_id=?",f.version()))
                .isEqualTo("REVIEW_COMMENT_CREATED:"+f.actor()+":IN_REVIEW:IN_REVIEW:"+d.path("id").asString()+":liv148-test");
        assertThat(ReviewAuthorityTestServer.FRESH_CALLS.getOrDefault(f.actor(),0)).isEqualTo(fresh);
        assertThat(ReviewAuthorityTestServer.CORRELATIONS.get(f.actor())).isEqualTo("liv147-test");
    }
    @Test void acceptsNullOmittedAndMaximumSizeWithoutInventingClassificationOrDedupe() throws Exception {
        var f=writer();assertThat(created(post(f,"{\"message\":\"general\"}")).path("sectionRef").isNull()).isTrue();
        assertThat(created(post(f,"{\"message\":\"general\",\"sectionRef\":null}")).path("sectionRef").isNull()).isTrue();
        var d=created(post(f,json.writeValueAsString(Map.of("message","x".repeat(10000),"sectionRef","s".repeat(255)))));
        assertThat(d.path("message").asString()).hasSize(10000);assertThat(d.path("sectionRef").asString()).hasSize(255);
        assertThat(counts(f)).isEqualTo("0:3:3:0:1");
    }
    @Test void invalidPayloadAndClientIdentityFieldsNeverWrite() throws Exception {
        var f=writer();Object before=counts(f);
        for(String body:List.of("{}","null","[]","{","{\"message\":null}","{\"message\":\" \\n \\t\"}",
                "{\"message\":\"x\",\"sectionRef\":\" \"}","{\"message\":\"x\",\"sectionRef\":{}}",
                "{\"message\":123}","{\"message\":true}","{\"message\":\"x\",\"sectionRef\":123}",
                "{\"message\":\"x\",\"sectionRef\":\"\\u2003\"}",
                "{\"message\":\"x\",\"actorIdentityId\":\""+UUID.randomUUID()+"\"}","{\"message\":\"x\",\"type\":\"REQUEST_CHANGE\"}",
                "{\"message\":\"x\",\"decision\":\"RETURN_FOR_REVISION\"}","{\"message\":\"x\\u0000y\"}",
                json.writeValueAsString(Map.of("message","x".repeat(10001))),json.writeValueAsString(Map.of("message","x","sectionRef","s".repeat(256)))))
            problem(post(f,body),400,"INVALID_REQUEST");
        assertThat(counts(f)).isEqualTo(before);
    }
    @Test void requiresStaffAndMutationPermissionInSameWorkspaceGrant() throws Exception {
        var f=writer();Object before=counts(f);
        for(var roles:List.of(List.of("DEVELOPER"),List.of("MANAGER"),List.of("TECHNICAL_LEAD"),List.<String>of())){
            grant(f,f.tenant(),f.workspace(),roles,List.of("DOCUMENT_STAFF_REVIEW","DOCUMENT_READ","WORKSPACE_VIEW"),List.of(f.repository()));
            problem(post(f,"{\"message\":\"x\"}"),403,"REVIEW_FORBIDDEN");
        }
        grant(f,f.tenant(),f.workspace(),List.of("STAFF"),List.of("DOCUMENT_READ","WORKSPACE_VIEW"),List.of(f.repository()));
        problem(post(f,"{\"message\":\"x\"}"),403,"REVIEW_FORBIDDEN");
        ReviewAuthorityTestServer.CONTEXTS.put(f.actor(),ReviewAuthorityTestServer.context(f.actor(),f.tenant(),List.of(
                ReviewAuthorityTestServer.grant(f.workspace(),List.of("STAFF"),List.of(),List.of(f.repository())),
                ReviewAuthorityTestServer.grant(UUID.randomUUID(),List.of("DEVELOPER"),List.of("DOCUMENT_STAFF_REVIEW"),List.of(f.repository())))));
        problem(post(f,"{\"message\":\"x\"}"),403,"REVIEW_FORBIDDEN");assertThat(counts(f)).isEqualTo(before);
    }
    @Test void rejectsForeignTenantWorkspaceRepositoryAndMissingVersionWithoutWrites() throws Exception {
        var f=writer();Object before=counts(f);
        var other=writer();problem(postAt(port,other.version(),tokenFor(f),"{\"message\":\"x\"}"),404,"DOCUMENT_VERSION_NOT_FOUND");
        problem(postAt(port,UUID.randomUUID(),tokenFor(f),"{\"message\":\"x\"}"),404,"DOCUMENT_VERSION_NOT_FOUND");
        grant(f,f.tenant(),UUID.randomUUID(),List.of("STAFF"),List.of("DOCUMENT_STAFF_REVIEW"),List.of(f.repository()));
        problem(post(f,"{\"message\":\"x\"}"),404,"DOCUMENT_VERSION_NOT_FOUND");
        grant(f,f.tenant(),f.workspace(),List.of("STAFF"),List.of("DOCUMENT_STAFF_REVIEW"),List.of(UUID.randomUUID()));
        problem(post(f,"{\"message\":\"x\"}"),404,"DOCUMENT_VERSION_NOT_FOUND");assertThat(counts(f)).isEqualTo(before);
    }
    @Test void repositoryFreeCommentStillRequiresCorrectWorkspace() throws Exception {
        var f=writer();execute("UPDATE document.documents SET repository_connection_id=NULL WHERE document_id=?",f.document());
        grant(f,f.tenant(),f.workspace(),List.of("STAFF"),List.of("DOCUMENT_STAFF_REVIEW"),List.of());created(post(f,"{\"message\":\"x\"}"));
        grant(f,f.tenant(),UUID.randomUUID(),List.of("STAFF"),List.of("DOCUMENT_STAFF_REVIEW"),List.of());
        problem(post(f,"{\"message\":\"x\"}"),404,"DOCUMENT_VERSION_NOT_FOUND");
    }
    @Test void everyOtherWorkflowStateIsRejectedWithoutImplicitReturnOrRevisionChange() throws Exception {
        var f=writer();Object before=counts(f);
        for(String[] state:List.of(new String[]{"DRAFT",null},new String[]{"IN_REVIEW","MANAGER_APPROVAL"},new String[]{"APPROVED",null},new String[]{"PUBLISHED",null})){
            execute("UPDATE document.document_versions SET state=?,review_stage=? WHERE document_version_id=?",state[0],state[1],f.version());
            problem(post(f,"{\"message\":\"Please return for revision\"}"),409,"STATE_TRANSITION_FORBIDDEN");
            assertThat(counts(f)).isEqualTo(before);
        }
    }
    @Test void auditFailureRollsBackAlreadyFlushedCommentAndAllowsLaterRetry() throws Exception {
        var f=writer();String suffix=f.version().toString().replace("-","");String fn="document.fail_comment_audit_"+suffix,tr="fail_comment_audit_"+suffix;
        execute("CREATE FUNCTION "+fn+"() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.document_version_id='"+f.version()+"'::uuid THEN RAISE EXCEPTION 'test audit failure'; END IF; RETURN NEW; END $$");
        execute("CREATE TRIGGER "+tr+" BEFORE INSERT ON document.document_audits FOR EACH ROW EXECUTE FUNCTION "+fn+"()");
        try{Object before=counts(f);problem(post(f,"{\"message\":\"x\"}"),500,"PERSISTENCE_ERROR");assertThat(counts(f)).isEqualTo(before);}
        finally{execute("DROP TRIGGER "+tr+" ON document.document_audits");execute("DROP FUNCTION "+fn+"()");}
        created(post(f,"{\"message\":\"x\"}"));assertThat(counts(f)).isEqualTo("0:1:1:0:1");
    }
    @Test void waitsForVersionLockThenRejectsCommentAfterConcurrentReviewCompletion() throws Exception {
        var f=writer();Object before=counts(f);
        try(var c=admin();var executor=Executors.newSingleThreadExecutor()){
            c.setAutoCommit(false);
            try(var s=c.prepareStatement("UPDATE document.document_versions SET review_stage='MANAGER_APPROVAL' WHERE document_version_id=?")){s.setObject(1,f.version());s.executeUpdate();}
            var future=executor.submit(()->post(f,"{\"message\":\"late comment\"}"));
            try{Thread.sleep(200);assertThat(future.isDone()).isFalse();}finally{c.commit();}
            problem(future.get(5,TimeUnit.SECONDS),409,"STATE_TRANSITION_FORBIDDEN");assertThat(counts(f)).isEqualTo(before);
        }
    }
    @Test void authenticationAuthorityAndTransportFailuresAreClosed() throws Exception {
        var f=writer();Object before=counts(f);
        problem(postAt(port,f.version(),null,"{\"message\":\"x\"}"),401,"UNAUTHENTICATED");
        problem(postAt(port,f.version(),tokenFor(f)+"x","{\"message\":\"x\"}"),401,"UNAUTHENTICATED");
        for(int status:List.of(401,403,503)){
            ReviewAuthorityTestServer.STATUSES.put(f.actor(),status);
            problem(post(f,"{\"message\":\"x\"}"),status,status==401?"UNAUTHENTICATED":status==403?"REVIEW_FORBIDDEN":"AUTHORIZATION_UNAVAILABLE");
        }
        ReviewAuthorityTestServer.STATUSES.remove(f.actor());
        problem(postAt(port,"invalid",tokenFor(f),"{\"message\":\"x\"}",Map.of()),400,"INVALID_REQUEST");
        problem(postAt(port,f.version().toString(),tokenFor(f),"x",Map.of("Content-Type","text/plain")),415,"UNSUPPORTED_MEDIA_TYPE");
        problem(postAt(port,f.version().toString(),tokenFor(f),"{\"message\":\"x\"}",Map.of("Accept","application/xml")),406,"NOT_ACCEPTABLE");
        assertThat(counts(f)).isEqualTo(before);
    }
    @Test void canonicalAndRuntimePostContractAgreeOnResponsesAndTypedSchema() throws Exception {
        var f=writer();
        var r=HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/v3/api-docs")).header("Authorization","Bearer "+tokenFor(f)).GET().build(),HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        var runtime=json.readTree(r.body());
        var options=new org.yaml.snakeyaml.LoaderOptions();options.setMaxAliasesForCollections(1000);
        var yaml=new org.yaml.snakeyaml.Yaml(options).load(java.nio.file.Files.readString(java.nio.file.Path.of("../../contracts/openapi/s04-document.yaml")));
        var canonical=json.valueToTree(yaml);
        var op=runtime.path("paths").path("/api/v1/document-versions/{versionId}/review-comments").path("post");
        var expected=canonical.path("paths").path("/api/v1/document-versions/{versionId}/review-comments").path("post");
        assertThat(op.path("operationId").asString()).isEqualTo("api118_post");
        assertThat(op.path("responses").propertyNames()).containsExactlyInAnyOrderElementsOf(expected.path("responses").propertyNames());
        var dto=runtime.path("components").path("schemas").path("ReviewCommentCreate");
        assertThat(dto.path("properties").propertyNames()).containsExactlyInAnyOrder("message","sectionRef");
        assertThat(dto.path("required").get(0).asString()).isEqualTo("message");
        assertThat(dto.path("additionalProperties").asBoolean()).isFalse();
        for(String p:List.of("message","sectionRef"))assertThat(dto.path("properties").path(p).path("maxLength"))
                .isEqualTo(canonical.path("components").path("schemas").path("ReviewCommentCreate").path("properties").path(p).path("maxLength"));
        assertThat(op.path("requestBody").path("required").asBoolean()).isTrue();
        assertThat(op.path("responses").path("201").path("headers").propertyNames()).contains("Cache-Control","X-Correlation-ID");
    }

    @Test void runtimeRlsRejectsForeignTenantInsertAndAppendOnlyPermissionsRejectUpdateDelete() throws Exception {
        var f=writer();var foreign=writer();
        var d=created(post(f,"{\"message\":\"Append only\"}"));Object before=counts(f);
        try(var c=java.sql.DriverManager.getConnection(databaseUrl(),"ld_s04_app",runtimePassword())){
            c.setAutoCommit(false);
            try(var s=c.createStatement()){
                s.execute("SELECT set_config('app.tenant_id','"+f.tenant()+"',true)");
                assertThatThrownBy(()->s.execute("INSERT INTO document.review_comments(tenant_id,document_version_id,actor_identity_id,message) VALUES ('"+foreign.tenant()+"','"+foreign.version()+"','"+f.actor()+"','cross tenant')"))
                        .isInstanceOf(java.sql.SQLException.class).satisfies(e->assertThat(((java.sql.SQLException)e).getSQLState()).isEqualTo("42501"));
                c.rollback();
                s.execute("SELECT set_config('app.tenant_id','"+f.tenant()+"',true)");
                assertThatThrownBy(()->s.execute("UPDATE document.review_comments SET message='rewritten' WHERE review_comment_id='"+d.path("id").asString()+"'"))
                        .isInstanceOf(java.sql.SQLException.class);c.rollback();
                s.execute("SELECT set_config('app.tenant_id','"+f.tenant()+"',true)");
                assertThatThrownBy(()->s.execute("DELETE FROM document.review_comments WHERE review_comment_id='"+d.path("id").asString()+"'"))
                        .isInstanceOf(java.sql.SQLException.class);c.rollback();
            }
        }
        assertThat(counts(f)).isEqualTo(before);
    }

    @Test void lockTimeoutFailsWithoutPartialCommentOrAuditAndNextRequestRecovers() throws Exception {
        var f=writer();Object before=counts(f);
        try(var c=admin()){
            c.setAutoCommit(false);try(var s=c.createStatement()){
                s.execute("SELECT 1 FROM document.document_versions WHERE document_version_id='"+f.version()+"' FOR UPDATE");
                problem(post(f,"{\"message\":\"Times out\"}"),500,"PERSISTENCE_ERROR");
            }finally{c.rollback();}
        }
        assertThat(counts(f)).isEqualTo(before);created(post(f,"{\"message\":\"Recovered\"}"));
    }
}
