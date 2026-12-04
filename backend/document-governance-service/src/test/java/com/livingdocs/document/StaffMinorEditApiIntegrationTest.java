package com.livingdocs.document;

import com.livingdocs.document.dto.request.StaffMinorEditRequest;
import com.livingdocs.document.security.FinalApprovalEditorGuard;
import com.livingdocs.document.repository.DocumentVersionRepository;
import com.livingdocs.document.exception.StaffEditException;
import java.net.URI;
import java.net.http.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static com.livingdocs.document.ReviewApiIntegrationTest.*;
import static com.livingdocs.document.ReviewCommentsApiIntegrationTest.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"springdoc.api-docs.enabled=true","spring.datasource.hikari.maximum-pool-size=2"})
class StaffMinorEditApiIntegrationTest extends PostgresTestSupport {
    static final String CONTENT="# Guide\n\nUsers signn in with email.\n\nOther paragraph remains.\n";
    @LocalServerPort int port;
    @Autowired PlatformTransactionManager transactions;
    @Autowired DocumentVersionRepository scopes;
    @Autowired FinalApprovalEditorGuard editorGuard;
    private final JsonMapper json=new JsonMapper();
    static Fixture editable() throws Exception {
        var f=ReviewCommentCreateApiIntegrationTest.writer();
        execute("UPDATE document.document_versions SET source_target_kind='TRACKED_BRANCH',source_target_ref='refs/heads/main',source_config_revision='1',source_captured_at=now() WHERE document_version_id=?",f.version());
        execute("UPDATE document.content_revisions SET content_text=?,content_format='MARKDOWN',editor_identity_id=? WHERE document_version_id=?",CONTENT,UUID.randomUUID(),f.version());
        return f;
    }
    static String payload(){return new JsonMapper().writeValueAsString(StaffMinorEditPolicyTest.request(CONTENT,"signn","sign"));}
    static HttpResponse<String> patchAt(int port,UUID version,String token,String body,String etag) throws Exception {
        var r=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/document-versions/"+version+"/staff-edits"))
                .header("Content-Type","application/json").header("X-Correlation-ID","liv149-test");
        if(token!=null)r.header("Authorization","Bearer "+token);if(etag!=null)r.header("If-Match",etag);
        return HttpClient.newHttpClient().send(r.method("PATCH",HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
    }
    private HttpResponse<String> patch(Fixture f) throws Exception {return patchAt(port,f.version(),tokenFor(f),payload(),etag(f,0));}
    static String etag(Fixture f,int revision){return "\""+f.version()+":revision-"+revision+"\"";}
    private void problem(HttpResponse<String> r,int status,String code){
        assertThat(r.statusCode()).as(r.body()).isEqualTo(status);assertThat(r.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/problem+json");
        assertThat(json.readTree(r.body()).path("code").asString()).isEqualTo(code);assertThat(r.body()).doesNotContain("test audit failure","INSERT INTO","org.postgresql");
    }
    static Object counts(Fixture f) throws Exception {
        return scalar("SELECT revision::text||':'||(SELECT count(*) FROM document.content_revisions WHERE document_version_id=?)||':'||(SELECT count(*) FROM document.document_audits WHERE document_version_id=?) FROM document.document_versions WHERE document_version_id=?",f.version(),f.version(),f.version());
    }
    private JsonNode get(Fixture f,String route) throws Exception {
        var r=HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/document-versions/"+f.version()+route)).header("Authorization","Bearer "+tokenFor(f)).GET().build(),HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);return json.readTree(r.body()).path("data");
    }
    @Test void correctionAppendsSnapshotEditorAndAuditWithoutChangingWorkflowOrBinding() throws Exception {
        var f=editable();var before=get(f,"/review-context");var response=patch(f);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);assertThat(response.headers().firstValue("ETag")).contains(etag(f,1));
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");assertThat(response.headers().firstValue("X-Correlation-ID")).contains("liv149-test");
        var body=json.readTree(response.body());assertThat(body.path("code").asString()).isEqualTo("STAFF_MINOR_EDITED");
        assertThat(counts(f)).isEqualTo("1:2:1");var after=get(f,"/review-context");
        assertThat(after.path("content").asString()).isEqualTo(CONTENT.replace("signn","sign"));assertThat(after.path("contentRevisionNo").asInt()).isEqualTo(2);
        assertThat(body.path("data").path("state").asString()).isEqualTo("IN_REVIEW");assertThat(body.path("data").path("reviewStage").asString()).isEqualTo("STAFF_REVIEW");
        assertThat(after.path("version").path("sourceBinding")).isEqualTo(before.path("version").path("sourceBinding"));
        assertThat(scalar("SELECT editor_identity_id FROM document.content_revisions WHERE document_version_id=? AND revision_no=2",f.version())).isEqualTo(f.actor());
        assertThat(scalar("SELECT content_text FROM document.content_revisions WHERE document_version_id=? AND revision_no=1",f.version())).isEqualTo(CONTENT);
        assertThat(scalar("SELECT action||':'||(metadata->'authorization'->>'action')||':'||(metadata->>'previousRevision')||':'||(metadata->>'newRevision') FROM document.document_audits WHERE document_version_id=?",f.version())).isEqualTo("STAFF_MINOR_EDITED:DOCUMENT_STAFF_REVIEW:0:1");
        assertThat(ReviewAuthorityTestServer.FRESH_CALLS.get(f.actor())).isEqualTo(1);
        var history=get(f,"/review-history");assertThat(history.path("items").toString()).contains("STAFF_MINOR_EDITED","CONTENT_REVISION_CREATED",f.actor().toString());
    }
    @Test void strongPreconditionsRejectMissingStaleWrongVersionAndContextEtagWorks() throws Exception {
        var f=editable();problem(patchAt(port,f.version(),tokenFor(f),payload(),null),428,"PRECONDITION_REQUIRED");
        problem(patchAt(port,f.version(),tokenFor(f),payload(),"W/"+etag(f,0)),400,"INVALID_IF_MATCH");
        problem(patchAt(port,f.version(),tokenFor(f),payload(),etag(f,2)),412,"REVISION_CONFLICT");
        problem(patchAt(port,f.version(),tokenFor(f),payload(),"\""+UUID.randomUUID()+":revision-0\""),412,"REVISION_CONFLICT");
        var context=get(f,"/review-context");String contextTag=com.livingdocs.document.controller.VersionEtags.formatContext(f.version(),0,json.writeValueAsBytes(context));
        assertThat(patchAt(port,f.version(),tokenFor(f),payload(),contextTag).statusCode()).isEqualTo(200);
        problem(patch(f),412,"REVISION_CONFLICT");assertThat(counts(f)).isEqualTo("1:2:1");
    }
    @Test void invalidJsonTypesIdentityFieldsAndOutOfScopeCorrectionsNeverWrite() throws Exception {
        var f=editable();Object before=counts(f);
        for(String b:List.of("{}","null","{","{\"baseContentRevisionNo\":true,\"corrections\":[],\"reason\":\"x\"}",
                payload().replace("\"reason\":\"Correct typo\"","\"reason\":\" \""),payload().replace("\"baseContentRevisionNo\":1","\"baseContentRevisionNo\":1.5"),
                payload().substring(0,payload().length()-1)+",\"actorIdentityId\":\""+f.actor()+"\"}"))problem(patchAt(port,f.version(),tokenFor(f),b,etag(f,0)),400,"INVALID_REQUEST");
        var bad=StaffMinorEditPolicyTest.request(CONTENT,"Guide","Other");
        problem(patchAt(port,f.version(),tokenFor(f),json.writeValueAsString(bad),etag(f,0)),422,"EDIT_SCOPE_INVALID");assertThat(counts(f)).isEqualTo(before);
    }
    @Test void scopedStaffPermissionIsRequiredAndForeignResourcesAreNotExposed() throws Exception {
        var f=editable();var other=editable();problem(patchAt(port,other.version(),tokenFor(f),payload(),etag(other,0)),404,"DOCUMENT_VERSION_NOT_FOUND");
        grant(f,f.tenant(),f.workspace(),List.of("DEVELOPER"),List.of("DOCUMENT_STAFF_REVIEW"),List.of(f.repository()));problem(patch(f),403,"REVIEW_FORBIDDEN");
        grant(f,f.tenant(),f.workspace(),List.of("STAFF"),List.of("DOCUMENT_READ"),List.of(f.repository()));problem(patch(f),403,"REVIEW_FORBIDDEN");
        grant(f,f.tenant(),UUID.randomUUID(),List.of("STAFF"),List.of("DOCUMENT_STAFF_REVIEW"),List.of(f.repository()));problem(patch(f),404,"DOCUMENT_VERSION_NOT_FOUND");
        grant(f,f.tenant(),f.workspace(),List.of("STAFF"),List.of("DOCUMENT_STAFF_REVIEW"),List.of());problem(patch(f),404,"DOCUMENT_VERSION_NOT_FOUND");assertThat(counts(f)).isEqualTo("0:1:0");
    }
    @Test void wrongStateMissingSnapshotIncompleteBindingAndRepositoryFreeFailClosed() throws Exception {
        var f=editable();execute("UPDATE document.document_versions SET state='DRAFT',review_stage=NULL WHERE document_version_id=?",f.version());problem(patch(f),409,"STATE_TRANSITION_FORBIDDEN");
        execute("UPDATE document.document_versions SET state='IN_REVIEW',review_stage='STAFF_REVIEW',source_target_ref=NULL WHERE document_version_id=?",f.version());problem(patch(f),422,"SOURCE_EVIDENCE_INSUFFICIENT");
        execute("UPDATE document.document_versions SET source_target_ref='refs/heads/main' WHERE document_version_id=?",f.version());
        execute("UPDATE document.content_revisions SET content_text=NULL,content_format=NULL WHERE document_version_id=?",f.version());problem(patch(f),409,"EDIT_SNAPSHOT_UNAVAILABLE");
        execute("UPDATE document.documents SET repository_connection_id=NULL WHERE document_id=?",f.document());problem(patch(f),503,"AUTHORIZATION_UNAVAILABLE");assertThat(counts(f)).isEqualTo("0:1:0");
    }
    @Test void freshDenyOutageAndMalformedDecisionDoNotMutate() throws Exception {
        var f=editable();ReviewAuthorityTestServer.FRESH_DECISIONS.put(f.actor(),"DENY");problem(patch(f),403,"REVIEW_FORBIDDEN");
        ReviewAuthorityTestServer.FRESH_DECISIONS.put(f.actor(),"BAD");problem(patch(f),503,"AUTHORIZATION_UNAVAILABLE");
        ReviewAuthorityTestServer.FRESH_STATUSES.put(f.actor(),503);problem(patch(f),503,"AUTHORIZATION_UNAVAILABLE");assertThat(counts(f)).isEqualTo("0:1:0");
    }
    private void afterAllow(Fixture f,String sql,Object...args){ReviewAuthorityTestServer.AFTER_EVALUATION.put(f.actor(),()->{try{execute(sql,args);}catch(Exception e){throw new RuntimeException(e);}});}
    @Test void concurrentStateRevisionSourceTemplateAndContentChangesAfterAllowAreRechecked() throws Exception {
        for(int i=0;i<6;i++){
            var f=editable();switch(i){
                case 0->afterAllow(f,"UPDATE document.document_versions SET review_stage='MANAGER_APPROVAL' WHERE document_version_id=?",f.version());
                case 1->afterAllow(f,"UPDATE document.document_versions SET revision=revision+1 WHERE document_version_id=?",f.version());
                case 2->afterAllow(f,"UPDATE document.document_versions SET source_config_revision='changed' WHERE document_version_id=?",f.version());
                case 3->afterAllow(f,"UPDATE document.content_revisions SET content_text='Different content' WHERE document_version_id=?",f.version());
                case 4->afterAllow(f,"UPDATE document.documents SET repository_connection_id=? WHERE document_id=?",UUID.randomUUID(),f.document());
                case 5->{
                    UUID template=UUID.randomUUID(),tv=UUID.randomUUID();
                    execute("INSERT INTO document.document_templates(template_id,tenant_id,scope_type,scope_ref,name,document_type) VALUES (?,?,'TENANT',?,'Edit test','SDD')",template,f.tenant(),f.tenant());
                    execute("INSERT INTO document.template_versions(template_version_id,tenant_id,template_id,version_no,structure_ref) VALUES (?,?,?,1,'test://structure')",tv,f.tenant(),template);
                    afterAllow(f,"UPDATE document.document_versions SET template_version_id=? WHERE document_version_id=?",tv,f.version());
                }
            }
            try{var r=patch(f);assertThat(r.statusCode()).as(r.body()).isIn(404,409,412);assertThat(scalar("SELECT count(*) FROM document.content_revisions WHERE document_version_id=?",f.version())).isEqualTo(1L);assertThat(scalar("SELECT count(*) FROM document.document_audits WHERE document_version_id=?",f.version())).isEqualTo(0L);}
            finally{ReviewAuthorityTestServer.AFTER_EVALUATION.remove(f.actor());}
        }
    }
    @Test void auditFailureRollsBackSnapshotAndVersionIncrementThenRetryWorks() throws Exception {
        var f=editable();String suffix=f.version().toString().replace("-",""),fn="document.fail_edit_"+suffix,tr="fail_edit_"+suffix;
        execute("CREATE FUNCTION "+fn+"() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.document_version_id='"+f.version()+"'::uuid THEN RAISE EXCEPTION 'test audit failure'; END IF; RETURN NEW; END $$");
        execute("CREATE TRIGGER "+tr+" BEFORE INSERT ON document.document_audits FOR EACH ROW EXECUTE FUNCTION "+fn+"()");
        try{problem(patch(f),500,"PERSISTENCE_ERROR");assertThat(counts(f)).isEqualTo("0:1:0");}
        finally{execute("DROP TRIGGER "+tr+" ON document.document_audits");execute("DROP FUNCTION "+fn+"()");}
        assertThat(patch(f).statusCode()).isEqualTo(200);assertThat(counts(f)).isEqualTo("1:2:1");
    }
    @Test void simultaneousCorrectionsAtSameEtagHaveOneWinner() throws Exception {
        var f=editable();try(var executor=Executors.newFixedThreadPool(2)){
            var a=executor.submit(()->patch(f));var b=executor.submit(()->patch(f));
            assertThat(List.of(a.get(10,TimeUnit.SECONDS).statusCode(),b.get(10,TimeUnit.SECONDS).statusCode())).containsExactlyInAnyOrder(200,412);
        }assertThat(counts(f)).isEqualTo("1:2:1");
    }
    @Test void editorIdentityRemainsForbiddenAcrossReturnResubmitAndMultipleRoles() throws Exception {
        var f=editable();assertThat(patch(f).statusCode()).isEqualTo(200);
        grant(f,f.tenant(),f.workspace(),List.of("STAFF","MANAGER"),List.of("DOCUMENT_STAFF_REVIEW","DOCUMENT_READ","WORKSPACE_VIEW"),List.of(f.repository()));
        for(String state:List.of("DRAFT","IN_REVIEW")){
            execute("UPDATE document.document_versions SET state=?,review_stage=? WHERE document_version_id=?",state,state.equals("DRAFT")?null:"STAFF_REVIEW",f.version());
            assertThatThrownBy(()->new TransactionTemplate(transactions).execute(s->{scopes.setTenant(f.tenant());editorGuard.requireNotEditor(f.tenant(),f.version(),f.actor());return null;})).isInstanceOf(StaffEditException.class);
        }
        assertThatCode(()->new TransactionTemplate(transactions).execute(s->{scopes.setTenant(f.tenant());editorGuard.requireNotEditor(f.tenant(),f.version(),UUID.randomUUID());return null;})).doesNotThrowAnyException();
    }
    @Test void jwtAndAuthorityFailureAreRejectedBeforeWriting() throws Exception {
        var f=editable();problem(patchAt(port,f.version(),null,payload(),etag(f,0)),401,"UNAUTHENTICATED");
        problem(patchAt(port,f.version(),tokenFor(f)+"x",payload(),etag(f,0)),401,"UNAUTHENTICATED");
        ReviewAuthorityTestServer.STATUSES.put(f.actor(),503);problem(patch(f),503,"AUTHORIZATION_UNAVAILABLE");assertThat(counts(f)).isEqualTo("0:1:0");
    }
    @Test void runtimeContractMatchesConcreteCanonicalSchemas() throws Exception {
        var f=editable();var r=HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/v3/api-docs")).header("Authorization","Bearer "+tokenFor(f)).GET().build(),HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).isEqualTo(200);var runtime=json.readTree(r.body());var opts=new org.yaml.snakeyaml.LoaderOptions();opts.setMaxAliasesForCollections(1000);
        var canonical=json.valueToTree(new org.yaml.snakeyaml.Yaml(opts).load(java.nio.file.Files.readString(java.nio.file.Path.of("../../contracts/openapi/s04-document.yaml"))));
        var op=runtime.path("paths").path("/api/v1/document-versions/{versionId}/staff-edits").path("patch");
        var expected=canonical.path("paths").path("/api/v1/document-versions/{versionId}/staff-edits").path("patch");
        assertThat(op.path("responses").propertyNames()).containsExactlyInAnyOrderElementsOf(expected.path("responses").propertyNames());
        for(String name:List.of("StaffMinorEditRequest","StaffTextCorrection")){
            var a=runtime.path("components").path("schemas").path(name);var e=canonical.path("components").path("schemas").path(name);
            assertThat(a.path("properties").propertyNames()).containsExactlyInAnyOrderElementsOf(e.path("properties").propertyNames());
            var actualRequired=new HashSet<String>();a.path("required").forEach(n->actualRequired.add(n.asString()));
            var expectedRequired=new HashSet<String>();e.path("required").forEach(n->expectedRequired.add(n.asString()));assertThat(actualRequired).isEqualTo(expectedRequired);
            for(var p:e.path("properties").properties())for(String attr:List.of("type","format","minimum","minItems","maxItems","maxLength"))if(p.getValue().has(attr))assertThat(a.path("properties").path(p.getKey()).path(attr)).as(name+"."+p.getKey()+"."+attr).isEqualTo(p.getValue().path(attr));
        }
        assertThat(op.path("responses").path("200").path("headers").propertyNames()).containsExactlyInAnyOrder("ETag","Cache-Control","X-Correlation-ID");
    }
}
