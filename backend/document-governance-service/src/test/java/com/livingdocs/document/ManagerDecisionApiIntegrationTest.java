package com.livingdocs.document;

import com.livingdocs.document.controller.VersionEtags;
import com.livingdocs.document.model.SourceReviewValidation;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static com.livingdocs.document.ReviewApiIntegrationTest.execute;
import static com.livingdocs.document.ReviewApiIntegrationTest.scalar;
import static org.assertj.core.api.Assertions.*;

/** PostgreSQL/RLS is real; S01/S02/JWT are test-only authorities. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"springdoc.api-docs.enabled=true", "spring.config.import=", "spring.datasource.hikari.maximum-pool-size=1"})
@Import(ReviewSourceValidationTestConfiguration.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ManagerDecisionApiIntegrationTest extends PostgresTestSupport {
    static final String SHA_A = "a".repeat(40);
    static final String SHA_B = "b".repeat(40);

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper json;

    @Autowired
    ReviewSourceValidationTestConfiguration.TestValidator sourceValidator;

    final HttpClient http = HttpClient.newHttpClient();

    record Fixture(UUID tenant, UUID workspace, UUID repository, UUID collection,
                   UUID document, UUID version, UUID evidence,
                   UUID author, UUID staff, UUID manager) {}

    static Fixture fixture() throws Exception {
        return fixture("IN_REVIEW", "MANAGER_APPROVAL", SHA_A);
    }

    static Fixture fixture(String state, String reviewStage, String sourceSha) throws Exception {
        var f = new Fixture(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        execute("INSERT INTO document.document_collections(collection_id,tenant_id,workspace_id,name) VALUES (?,?,?,'Manager tests')",
                f.collection, f.tenant, f.workspace);
        execute("INSERT INTO document.documents(document_id,tenant_id,collection_id,repository_connection_id,title,ownership_ref) VALUES (?,?,?,?,'Approval target','owner')",
                f.document, f.tenant, f.collection, f.repository);
        execute("""
                INSERT INTO document.document_versions(
                    document_version_id,tenant_id,document_id,version_no,state,review_stage,source_sha,
                    source_target_kind,source_target_ref,source_config_revision,source_captured_at,
                    creator_actor_ref,initiated_by_identity_id)
                VALUES (?,?,?,1,?,?,?,'TRACKED_BRANCH','refs/heads/main','cfg-1',?,?,?)
                """,
                f.version, f.tenant, f.document, state, reviewStage, sourceSha,
                Timestamp.from(Instant.parse("2026-12-04T15:00:00Z")),
                f.author.toString(), f.author);
        execute("INSERT INTO document.content_revisions(tenant_id,document_version_id,revision_no,content_ref,editor_identity_id) VALUES (?,?,1,'s3://draft/1',?)",
                f.tenant, f.version, f.author);
        ProvenanceTestFixtures.human(f.version, f.author);
        execute("INSERT INTO document.document_evidence_refs(document_evidence_id,tenant_id,document_version_id,evidence_type,source_ref) VALUES (?,?,?,'SOURCE','git://sha/" + SHA_A + "')",
                f.evidence, f.tenant, f.version);
        ReviewSourceValidationTestConfiguration.HEADS.put(f.repository, SHA_A);
        grantManager(f.manager, f.tenant, f.workspace, List.of(f.repository));
        grantStaff(f.staff, f.tenant, f.workspace, List.of(f.repository));
        return f;
    }

    static void grantManager(UUID actor, UUID tenant, UUID workspace, List<UUID> repos) {
        ReviewAuthorityTestServer.CONTEXTS.put(actor, ReviewAuthorityTestServer.context(actor, tenant,
                List.of(ReviewAuthorityTestServer.grant(workspace, List.of("MANAGER"),
                        List.of("WORKSPACE_VIEW", "DOCUMENT_READ", "DOCUMENT_FINAL_APPROVE"), repos))));
        ReviewAuthorityTestServer.FRESH_DECISIONS.put(actor, "ALLOW");
    }

    static void grantStaff(UUID actor, UUID tenant, UUID workspace, List<UUID> repos) {
        ReviewAuthorityTestServer.CONTEXTS.put(actor, ReviewAuthorityTestServer.context(actor, tenant,
                List.of(ReviewAuthorityTestServer.grant(workspace, List.of("STAFF"),
                        List.of("WORKSPACE_VIEW", "DOCUMENT_READ", "DOCUMENT_STAFF_REVIEW"), repos))));
        ReviewAuthorityTestServer.FRESH_DECISIONS.put(actor, "ALLOW");
    }

    static String token(UUID subject) throws Exception {
        var claims = new JWTClaimsSet.Builder()
                .subject(subject.toString())
                .issuer(ISSUER)
                .audience("s04-test")
                .issueTime(Date.from(Instant.now().minusSeconds(5)))
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(KEY));
        return jwt.serialize();
    }

    static String snapshot(UUID versionId) throws Exception {
        return scalar("""
                SELECT v.state || '|' || coalesce(v.review_stage,'') || '|' || v.revision
                  || '|' || (SELECT count(*) FROM document.approval_decisions a WHERE a.document_version_id = v.document_version_id)
                  || '|' || (SELECT count(*) FROM document.document_audits d WHERE d.document_version_id = v.document_version_id)
                FROM document.document_versions v WHERE v.document_version_id = ?
                """, versionId).toString();
    }

    HttpResponse<String> decide(UUID versionId, String token, String body, String key, String etag) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/document-versions/" + versionId + "/manager-decisions"))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("X-Correlation-ID", "liv-180-test")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (key != null) {
            builder.header("Idempotency-Key", key);
        }
        if (etag != null) {
            builder.header("If-Match", etag);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> get(String path, String token) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Accept", "application/json")
                .header("X-Correlation-ID", "liv-180-test")
                .GET();
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    JsonNode data(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(response.headers().firstValue("X-Correlation-ID")).contains("liv-180-test");
        var envelope = json.readTree(response.body());
        assertThat(envelope.propertyNames()).containsExactlyInAnyOrder("code", "message", "data");
        assertThat(envelope.path("code").asString()).isEqualTo("MANAGER_DECISION_RECORDED");
        assertThat(envelope.path("message").asString()).isEqualTo("Manager decision recorded");
        return envelope.path("data");
    }

    void problem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/problem+json");
        var body = json.readTree(response.body());
        assertThat(body.path("status").asInt()).isEqualTo(status);
        assertThat(body.path("code").asString()).isEqualTo(code);
        assertThat(body.path("correlationId").asString()).isEqualTo("liv-180-test");
        if (status == 401) {
            assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer");
        }
    }

    @Test
    void finalApprove_transitionsToApprovedPersistsAuditAndUpdatesQueueAndContext() throws Exception {
        var f = fixture();
        String payload = json.writeValueAsString(Map.of(
                "decision", "FINAL_APPROVE",
                "reason", "Verified against current source",
                "evidenceRefs", List.of(f.evidence)));

        int s02Before = sourceValidator.calls(f.version);
        var response = decide(f.version, token(f.manager), payload, "final-approve-1", VersionEtags.format(f.version, 0));
        var data = data(response);

        assertThat(response.headers().firstValue("ETag")).contains(VersionEtags.format(f.version, 1));
        assertThat(data.path("documentId").asString()).isEqualTo(f.document.toString());
        assertThat(data.path("versionId").asString()).isEqualTo(f.version.toString());
        assertThat(data.path("state").asString()).isEqualTo("APPROVED");
        assertThat(data.path("reviewStage").isNull()).isTrue();
        assertThat(data.path("revision").asLong()).isEqualTo(1L);
        assertThat(data.path("sourceBinding").path("repositoryConnectionId").asString()).isEqualTo(f.repository.toString());
        assertThat(data.path("sourceBinding").path("headSha").asString()).isEqualTo(SHA_A);
        assertThat(data.path("sourceBinding").path("targetKind").asString()).isEqualTo("TRACKED_BRANCH");
        assertThat(data.path("sourceBinding").path("targetRef").asString()).isEqualTo("refs/heads/main");
        assertThat(data.path("sourceBinding").path("configRevision").asString()).isEqualTo("cfg-1");
        assertThat(sourceValidator.calls(f.version) - s02Before).isEqualTo(1);

        assertThat(scalar("SELECT state || '|' || coalesce(review_stage,'') || '|' || revision FROM document.document_versions WHERE document_version_id=?", f.version))
                .isEqualTo("APPROVED||1");
        assertThat(scalar("SELECT count(*) FROM document.approval_decisions WHERE document_version_id=? AND decision='FINAL_APPROVE' AND round_no=1 AND resulting_state='APPROVED' AND resulting_stage IS NULL AND expected_revision=0 AND resulting_revision=1", f.version))
                .isEqualTo(1L);
        assertThat(scalar("SELECT action FROM document.document_audits WHERE document_version_id=?", f.version))
                .isEqualTo("MANAGER_FINAL_APPROVE");
        assertThat(scalar("SELECT metadata->'sourceValidation'->>'validationId' FROM document.document_audits WHERE document_version_id=?", f.version))
                .isEqualTo("test-validation-" + f.version);
        assertThat(scalar("SELECT metadata->'authorization'->>'action' FROM document.document_audits WHERE document_version_id=?", f.version))
                .isEqualTo("DOCUMENT_FINAL_APPROVE");

        // Removed from API-122 queue; API-123 reflects APPROVED & decision history.
        var queue = json.readTree(get("/api/v1/approval-queue", token(f.manager)).body()).path("data").path("items");
        List<String> queueIds = new ArrayList<>();
        queue.forEach(item -> queueIds.add(item.path("versionId").asString()));
        assertThat(queueIds).doesNotContain(f.version.toString());

        var context = json.readTree(get("/api/v1/document-versions/" + f.version + "/approval-context", token(f.manager)).body()).path("data");
        assertThat(context.path("awaitingManagerDecision").asBoolean()).isFalse();
        assertThat(context.path("approvalDecisions")).hasSize(1);
        assertThat(context.path("approvalDecisions").get(0).path("decision").asString()).isEqualTo("FINAL_APPROVE");
    }

    @Test
    void returnAndRejectTransitions_skipS02EvenWhenStaleOrUnavailable() throws Exception {
        // Case 1: RETURN_TO_STAFF while S02 reports STALE SHA.
        var f1 = fixture();
        ReviewSourceValidationTestConfiguration.HEADS.put(f1.repository, SHA_B);
        int c1 = sourceValidator.calls(f1.version);
        var r1 = decide(f1.version, token(f1.manager),
                json.writeValueAsString(Map.of("decision", "RETURN_TO_STAFF", "reason", "Staff missed citation")),
                "rts-1", VersionEtags.format(f1.version, 0));
        var d1 = data(r1);
        assertThat(d1.path("state").asString()).isEqualTo("IN_REVIEW");
        assertThat(d1.path("reviewStage").asString()).isEqualTo("STAFF_REVIEW");
        assertThat(d1.path("revision").asLong()).isEqualTo(1L);
        assertThat(r1.headers().firstValue("ETag")).contains(VersionEtags.format(f1.version, 1));
        assertThat(sourceValidator.calls(f1.version)).isEqualTo(c1);

        // Case 2: RETURN_TO_DEVELOPER while S02 throws unavailable.
        var f2 = fixture();
        sourceValidator.overrides.put(f2.version, v -> {
            throw SourceReviewValidation.unavailable();
        });
        int c2 = sourceValidator.calls(f2.version);
        var r2 = decide(f2.version, token(f2.manager),
                json.writeValueAsString(Map.of("decision", "RETURN_TO_DEVELOPER", "reason", "Needs architectural rewrite")),
                "rtd-1", VersionEtags.format(f2.version, 0));
        var d2 = data(r2);
        assertThat(d2.path("state").asString()).isEqualTo("DRAFT");
        assertThat(d2.path("reviewStage").isNull()).isTrue();
        assertThat(d2.path("revision").asLong()).isEqualTo(1L);
        assertThat(sourceValidator.calls(f2.version)).isEqualTo(c2);

        // Case 3: REJECT while S02 throws unavailable.
        var f3 = fixture();
        sourceValidator.overrides.put(f3.version, v -> {
            throw SourceReviewValidation.unavailable();
        });
        int c3 = sourceValidator.calls(f3.version);
        var r3 = decide(f3.version, token(f3.manager),
                json.writeValueAsString(Map.of("decision", "REJECT", "reason", "Superseded by another specification")),
                "rej-1", VersionEtags.format(f3.version, 0));
        var d3 = data(r3);
        assertThat(d3.path("state").asString()).isEqualTo("REJECTED");
        assertThat(d3.path("reviewStage").isNull()).isTrue();
        assertThat(d3.path("revision").asLong()).isEqualTo(1L);
        assertThat(sourceValidator.calls(f3.version)).isEqualTo(c3);
    }

    @Test
    void multiRoundFlow_incrementsApprovalRoundAcrossReturnToStaffAndStaffPass() throws Exception {
        var f = fixture();
        // Round 1: Manager returns to Staff
        var r1 = data(decide(f.version, token(f.manager),
                json.writeValueAsString(Map.of("decision", "RETURN_TO_STAFF", "reason", "Attach section 2 evidence")),
                "round-1", VersionEtags.format(f.version, 0)));
        assertThat(r1.path("revision").asLong()).isEqualTo(1L);

        // Staff PASS via API-120
        var staffPass = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/document-versions/" + f.version + "/staff-decisions"))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token(f.staff))
                .header("If-Match", VersionEtags.format(f.version, 1))
                .header("Idempotency-Key", "staff-pass-2")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("decision", "PASS", "evidenceRefs", List.of(f.evidence)))))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertThat(staffPass.statusCode()).as(staffPass.body()).isEqualTo(200);

        // Round 2: Manager FINAL_APPROVE
        var r2 = data(decide(f.version, token(f.manager),
                json.writeValueAsString(Map.of("decision", "FINAL_APPROVE")),
                "round-2", VersionEtags.format(f.version, 2)));
        assertThat(r2.path("state").asString()).isEqualTo("APPROVED");
        assertThat(r2.path("revision").asLong()).isEqualTo(3L);
        assertThat(scalar("SELECT max(round_no) FROM document.approval_decisions WHERE document_version_id=?", f.version)).isEqualTo(2);
    }

    @Test
    void noSelfFinalApproval_blocksInitiatorCreatorDraftEditorAndStaffMinorEditor() throws Exception {
        // 1. Initiator == Manager
        var f1 = fixture();
        execute("UPDATE document.document_versions SET initiated_by_identity_id=?, creator_actor_ref='legacy' WHERE document_version_id=?",
                f1.manager, f1.version);
        String before1 = snapshot(f1.version);
        int calls1 = sourceValidator.calls(f1.version);
        problem(decide(f1.version, token(f1.manager), "{\"decision\":\"FINAL_APPROVE\"}", "self-init", VersionEtags.format(f1.version, 0)),
                403, "SELF_APPROVAL_FORBIDDEN");
        assertThat(snapshot(f1.version)).isEqualTo(before1);
        assertThat(sourceValidator.calls(f1.version)).isEqualTo(calls1);

        // 2. Creator actor ref (uppercase UUID) == Manager
        var f2 = fixture();
        execute("UPDATE document.document_versions SET initiated_by_identity_id=NULL, creator_actor_ref=? WHERE document_version_id=?",
                f2.manager.toString().toUpperCase(Locale.ROOT), f2.version);
        String before2 = snapshot(f2.version);
        problem(decide(f2.version, token(f2.manager), "{\"decision\":\"FINAL_APPROVE\"}", "self-creator", VersionEtags.format(f2.version, 0)),
                403, "SELF_APPROVAL_FORBIDDEN");
        assertThat(snapshot(f2.version)).isEqualTo(before2);

        // 3. Draft content_revisions editor == Manager
        var f3 = fixture();
        execute("UPDATE document.content_revisions SET editor_identity_id=? WHERE document_version_id=?", f3.manager, f3.version);
        String before3 = snapshot(f3.version);
        problem(decide(f3.version, token(f3.manager), "{\"decision\":\"FINAL_APPROVE\"}", "self-draft-editor", VersionEtags.format(f3.version, 0)),
                403, "SELF_APPROVAL_FORBIDDEN");
        assertThat(snapshot(f3.version)).isEqualTo(before3);

        // 4. Staff Minor Edit content_revisions (revision 2) editor == Manager (multi-role user)
        var f4 = fixture();
        execute("INSERT INTO document.content_revisions(tenant_id,document_version_id,revision_no,content_ref,editor_identity_id) VALUES (?,?,2,'s3://minor/2',?)",
                f4.tenant, f4.version, f4.manager);
        String before4 = snapshot(f4.version);
        problem(decide(f4.version, token(f4.manager), "{\"decision\":\"FINAL_APPROVE\"}", "self-minor-editor", VersionEtags.format(f4.version, 0)),
                403, "SELF_APPROVAL_FORBIDDEN");
        assertThat(snapshot(f4.version)).isEqualTo(before4);
    }

    @Test void aiInitiatorInRevisionHistoryCannotFinalApprove() throws Exception {
        var f = fixture();
        execute("UPDATE document.document_versions SET origin='AI_GENERATED' WHERE document_version_id=?", f.version);
        execute("UPDATE document.content_revisions SET origin='AI_GENERATED',actor_kind='AI_EXECUTION',actor_ref='s05:execution:42',initiated_by_identity_id=?,human_contributors=CAST(? AS jsonb) WHERE document_version_id=?",
                f.manager, "[\"" + f.manager + "\"]", f.version);
        problem(decide(f.version, token(f.manager), "{\"decision\":\"FINAL_APPROVE\"}", "ai-self", VersionEtags.format(f.version, 0)),
                403, "SELF_APPROVAL_FORBIDDEN");
    }

    @Test void finalApprovalHistoryBindsTheExactContentRevisionAndHash() throws Exception {
        var f = fixture();
        execute("UPDATE document.document_versions SET origin='HUMAN_AUTHORED' WHERE document_version_id=?", f.version);
        execute("""
                UPDATE document.content_revisions SET content_text='hello',content_format='TEXT',origin='HUMAN_AUTHORED',
                  actor_kind='IDENTITY',actor_ref=?,initiated_by_identity_id=?,human_contributors=CAST(? AS jsonb),
                  provenance_verified=true,identity_verified=true,hash_algorithm='LD-CONTENT-v1/SHA-256',
                  content_hash='8160ea49a71bd6afc22f616124b93fb3a7a79b474d43d6886044d07fb7743855'
                WHERE document_version_id=?
                """, f.author.toString(), f.author, "[\"" + f.author + "\"]", f.version);
        data(decide(f.version, token(f.manager), "{\"decision\":\"FINAL_APPROVE\"}", "exact-content", VersionEtags.format(f.version, 0)));
        var response = get("/api/v1/document-versions/" + f.version + "/approval-history", token(f.manager));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        var approval = json.readTree(response.body()).at("/data/items/0");
        assertThat(approval.path("approvedContentRevisionId").asString()).isNotBlank();
        assertThat(approval.path("approvedContentHash").asString())
                .isEqualTo("8160ea49a71bd6afc22f616124b93fb3a7a79b474d43d6886044d07fb7743855");
        assertThat(approval.path("approvedContentHashAlgorithm").asString()).isEqualTo("LD-CONTENT-v1/SHA-256");
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing-ai-initiator", "missing-ai-evidence", "unlinked-external"})
    void finalApprovalFailsClosedForIncompleteOrAmbiguousProvenance(String scenario) throws Exception {
        var f = fixture();
        boolean external = scenario.equals("unlinked-external");
        String origin = external ? "EXTERNAL_GIT_IMPORT" : "AI_GENERATED";
        var evidence = external ? Map.of("sourceChangeRef", "s02:change:42", "repositoryConnectionId", f.repository.toString(),
                "commitSha", SHA_A, "blobSha", SHA_B, "sourcePath", "docs/design.md", "externalActorRef", "github:42",
                "importerIdentityId", f.author.toString())
                : Map.of("aiExecutionRef", "s05:execution:42", "provider", "fixture", "model", "fixture-model",
                "modelVersion", "v1", "promptVersion", "p1", "configVersion", "c1");
        execute("UPDATE document.document_versions SET origin=? WHERE document_version_id=?", origin, f.version);
        execute("""
                UPDATE document.content_revisions SET origin=?,actor_kind=?,actor_ref=?,editor_identity_id=NULL,
                  initiated_by_identity_id=?,human_contributors=CAST(? AS jsonb),provenance_evidence=CAST(? AS jsonb),identity_verified=?
                WHERE document_version_id=?
                """, origin, external ? "EXTERNAL_PRINCIPAL" : "AI_EXECUTION", external ? "github:42" : "s05:execution:42",
                scenario.equals("missing-ai-initiator") ? null : f.author,
                scenario.equals("missing-ai-initiator") ? "[]" : "[\"" + f.author + "\"]",
                scenario.equals("missing-ai-evidence") ? "{}" : json.writeValueAsString(evidence), !external, f.version);
        String before = snapshot(f.version);
        problem(decide(f.version, token(f.manager), "{\"decision\":\"FINAL_APPROVE\"}",
                scenario, VersionEtags.format(f.version, 0)), 409, "PROVENANCE_INCOMPLETE");
        assertThat(snapshot(f.version)).isEqualTo(before);
    }

    @Test
    void freshAuthorizationAndScope_enforce401_403_404_503AndD3RepoFreeFailClosed() throws Exception {
        var f = fixture();
        String before = snapshot(f.version);

        // 401 unauthenticated / bad signature
        problem(decide(f.version, null, "{\"decision\":\"FINAL_APPROVE\"}", "auth-1", VersionEtags.format(f.version, 0)),
                401, "UNAUTHENTICATED");
        problem(decide(f.version, token(f.manager) + "tamper", "{\"decision\":\"FINAL_APPROVE\"}", "auth-2", VersionEtags.format(f.version, 0)),
                401, "UNAUTHENTICATED");

        // 403 Staff or Tenant Owner without Manager workspace grant
        problem(decide(f.version, token(f.staff), "{\"decision\":\"FINAL_APPROVE\"}", "auth-staff", VersionEtags.format(f.version, 0)),
                403, "APPROVAL_FORBIDDEN");
        UUID tenantOwner = UUID.randomUUID();
        ReviewAuthorityTestServer.CONTEXTS.put(tenantOwner, Map.of(
                "identityId", tenantOwner,
                "tenantId", f.tenant,
                "authzRevision", 1,
                "evaluatedAt", Instant.now().toString(),
                "tenantRoles", List.of("TENANT_OWNER"),
                "tenantPermissions", List.of("TENANT_MANAGE"),
                "workspaceGrants", List.of()));
        problem(decide(f.version, token(tenantOwner), "{\"decision\":\"FINAL_APPROVE\"}", "auth-owner", VersionEtags.format(f.version, 0)),
                403, "APPROVAL_FORBIDDEN");

        // 403 Manager with grant in different workspace / different repo
        UUID wrongScopeManager = UUID.randomUUID();
        grantManager(wrongScopeManager, f.tenant, UUID.randomUUID(), List.of(f.repository));
        problem(decide(f.version, token(wrongScopeManager), "{\"decision\":\"FINAL_APPROVE\"}", "auth-ws", VersionEtags.format(f.version, 0)),
                403, "APPROVAL_FORBIDDEN");
        grantManager(wrongScopeManager, f.tenant, f.workspace, List.of(UUID.randomUUID()));
        problem(decide(f.version, token(wrongScopeManager), "{\"decision\":\"FINAL_APPROVE\"}", "auth-repo", VersionEtags.format(f.version, 0)),
                403, "APPROVAL_FORBIDDEN");

        // 403 S01 API-039 DENY even when API-038 snapshot still grants Manager
        ReviewAuthorityTestServer.FRESH_DECISIONS.put(f.manager, "DENY");
        problem(decide(f.version, token(f.manager), "{\"decision\":\"FINAL_APPROVE\"}", "auth-revoked", VersionEtags.format(f.version, 0)),
                403, "APPROVAL_FORBIDDEN");
        ReviewAuthorityTestServer.FRESH_DECISIONS.put(f.manager, "ALLOW");

        // 503 when S01 API-039 or API-038 is down
        ReviewAuthorityTestServer.FRESH_STATUSES.put(f.manager, 503);
        problem(decide(f.version, token(f.manager), "{\"decision\":\"FINAL_APPROVE\"}", "auth-s01-503", VersionEtags.format(f.version, 0)),
                503, "AUTHORIZATION_UNAVAILABLE");
        ReviewAuthorityTestServer.FRESH_STATUSES.remove(f.manager);

        ReviewAuthorityTestServer.STATUSES.put(f.manager, 503);
        problem(decide(f.version, token(f.manager), "{\"decision\":\"FINAL_APPROVE\"}", "auth-ctx-503", VersionEtags.format(f.version, 0)),
                503, "AUTHORIZATION_UNAVAILABLE");
        ReviewAuthorityTestServer.STATUSES.remove(f.manager);

        // 404 cross-tenant / absent version
        UUID otherTenantManager = UUID.randomUUID();
        grantManager(otherTenantManager, UUID.randomUUID(), f.workspace, List.of(f.repository));
        problem(decide(f.version, token(otherTenantManager), "{\"decision\":\"FINAL_APPROVE\"}", "auth-xtenant", VersionEtags.format(f.version, 0)),
                404, "DOCUMENT_VERSION_NOT_FOUND");
        UUID absent = UUID.randomUUID();
        problem(decide(absent, token(f.manager), "{\"decision\":\"FINAL_APPROVE\"}", "auth-absent", VersionEtags.format(absent, 0)),
                404, "DOCUMENT_VERSION_NOT_FOUND");

        assertThat(snapshot(f.version)).isEqualTo(before);

        // D3: repository_connection_id == NULL fails closed with 503 AUTHORIZATION_UNAVAILABLE (never downgrades to API-038)
        var repoFree = fixture();
        execute("UPDATE document.documents SET repository_connection_id=NULL WHERE document_id=?", repoFree.document);
        String repoFreeBefore = snapshot(repoFree.version);
        problem(decide(repoFree.version, token(repoFree.manager), "{\"decision\":\"FINAL_APPROVE\"}", "d3-repofree", VersionEtags.format(repoFree.version, 0)),
                503, "AUTHORIZATION_UNAVAILABLE");
        assertThat(snapshot(repoFree.version)).isEqualTo(repoFreeBefore);
    }

    @Test
    void finalApprove_blocksStaleSourceShaAndUnavailableS02WithoutMutatingDb() throws Exception {
        var f = fixture();
        String before = snapshot(f.version);

        // Stale SHA -> 409 SOURCE_CHANGED_REVALIDATION_REQUIRED
        ReviewSourceValidationTestConfiguration.HEADS.put(f.repository, SHA_B);
        problem(decide(f.version, token(f.manager), "{\"decision\":\"FINAL_APPROVE\"}", "stale-sha", VersionEtags.format(f.version, 0)),
                409, "SOURCE_CHANGED_REVALIDATION_REQUIRED");
        assertThat(snapshot(f.version)).isEqualTo(before);

        // S02 unavailable -> 503 SOURCE_VALIDATION_UNAVAILABLE
        ReviewSourceValidationTestConfiguration.HEADS.put(f.repository, SHA_A);
        sourceValidator.overrides.put(f.version, v -> {
            throw SourceReviewValidation.unavailable();
        });
        problem(decide(f.version, token(f.manager), "{\"decision\":\"FINAL_APPROVE\"}", "s02-down", VersionEtags.format(f.version, 0)),
                503, "SOURCE_VALIDATION_UNAVAILABLE");
        assertThat(snapshot(f.version)).isEqualTo(before);
    }

    @Test
    void validationStateMachineAndTransportErrors_returnExactProblemCodes() throws Exception {
        var f = fixture();
        String etag = VersionEtags.format(f.version, 0);

        // 422 missing/blank reason for RETURN_* and REJECT
        for (String d : List.of("RETURN_TO_STAFF", "RETURN_TO_DEVELOPER", "REJECT")) {
            problem(decide(f.version, token(f.manager), "{\"decision\":\"" + d + "\"}", "no-reason-" + d, etag),
                    422, "RETURN_REASON_REQUIRED");
            problem(decide(f.version, token(f.manager), "{\"decision\":\"" + d + "\",\"reason\":\"   \"}", "blank-reason-" + d, etag),
                    422, "RETURN_REASON_REQUIRED");
        }

        // 422 invalid/foreign evidenceRefs, duplicate evidenceRefs, >100 evidenceRefs
        problem(decide(f.version, token(f.manager),
                json.writeValueAsString(Map.of("decision", "FINAL_APPROVE", "evidenceRefs", List.of(UUID.randomUUID()))),
                "bad-ev", etag), 422, "REVIEW_EVIDENCE_INVALID");
        problem(decide(f.version, token(f.manager),
                json.writeValueAsString(Map.of("decision", "FINAL_APPROVE", "evidenceRefs", List.of(f.evidence, f.evidence))),
                "dup-ev", etag), 422, "DUPLICATE_EVIDENCE");
        List<UUID> tooMany = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            tooMany.add(UUID.randomUUID());
        }
        problem(decide(f.version, token(f.manager),
                json.writeValueAsString(Map.of("decision", "FINAL_APPROVE", "evidenceRefs", tooMany)),
                "limit-ev", etag), 422, "EVIDENCE_LIMIT_EXCEEDED");

        // 409 STATE_TRANSITION_FORBIDDEN for states other than IN_REVIEW / MANAGER_APPROVAL
        for (var pair : List.of(
                new String[]{"DRAFT", null},
                new String[]{"IN_REVIEW", "STAFF_REVIEW"},
                new String[]{"APPROVED", null},
                new String[]{"REJECTED", null},
                new String[]{"PUBLISHED", null},
                new String[]{"NEEDS_REVALIDATION", null},
                new String[]{"SUPERSEDED", null})) {
            var wrong = fixture(pair[0], pair[1], SHA_A);
            problem(decide(wrong.version, token(wrong.manager), "{\"decision\":\"FINAL_APPROVE\"}", "state-" + pair[0], VersionEtags.format(wrong.version, 0)),
                    409, "STATE_TRANSITION_FORBIDDEN");
        }

        // 400 unknown field, invalid enum (legacy RETURN_STAFF), bad UUID
        problem(decide(f.version, token(f.manager), "{\"decision\":\"FINAL_APPROVE\",\"extra\":true}", "bad-prop", etag),
                400, "INVALID_REQUEST");
        problem(decide(f.version, token(f.manager), "{\"decision\":\"RETURN_STAFF\",\"reason\":\"x\"}", "bad-enum", etag),
                400, "INVALID_REQUEST");
        var badUuid = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/document-versions/not-a-uuid/manager-decisions"))
                .header("Authorization", "Bearer " + token(f.manager))
                .header("Content-Type", "application/json")
                .header("X-Correlation-ID", "liv-180-test")
                .header("If-Match", etag)
                .header("Idempotency-Key", "bad-uuid")
                .POST(HttpRequest.BodyPublishers.ofString("{\"decision\":\"FINAL_APPROVE\"}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        problem(badUuid, 400, "INVALID_REQUEST");

        // 405, 406, 415
        var wrongMethod = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/document-versions/" + f.version + "/manager-decisions"))
                .header("Authorization", "Bearer " + token(f.manager))
                .header("X-Correlation-ID", "liv-180-test")
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        problem(wrongMethod, 405, "METHOD_NOT_ALLOWED");
        assertThat(wrongMethod.headers().firstValue("Allow").orElseThrow()).contains("POST");

        var wrongAccept = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/document-versions/" + f.version + "/manager-decisions"))
                .header("Authorization", "Bearer " + token(f.manager))
                .header("Content-Type", "application/json")
                .header("Accept", "application/xml")
                .header("X-Correlation-ID", "liv-180-test")
                .header("If-Match", etag)
                .header("Idempotency-Key", "bad-accept")
                .POST(HttpRequest.BodyPublishers.ofString("{\"decision\":\"FINAL_APPROVE\"}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        problem(wrongAccept, 406, "NOT_ACCEPTABLE");

        var wrongContentType = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/document-versions/" + f.version + "/manager-decisions"))
                .header("Authorization", "Bearer " + token(f.manager))
                .header("Content-Type", "text/plain")
                .header("X-Correlation-ID", "liv-180-test")
                .header("If-Match", etag)
                .header("Idempotency-Key", "bad-ct")
                .POST(HttpRequest.BodyPublishers.ofString("{\"decision\":\"FINAL_APPROVE\"}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        problem(wrongContentType, 415, "UNSUPPORTED_MEDIA_TYPE");
    }

    @Test
    void runtimeOpenApi_matchesStaticContractForApi124() throws Exception {
        var f = fixture();
        var runtime = json.readTree(get("/v3/api-docs", token(f.manager)).body());
        var options = new LoaderOptions();
        options.setMaxAliasesForCollections(1000);
        var reviewed = json.readTree(json.writeValueAsString(new Yaml(options).load(
                Files.readString(Path.of("../../contracts/openapi/s04-document.yaml")))));

        String path = "/api/v1/document-versions/{versionId}/manager-decisions";
        var actual = runtime.path("paths").path(path).path("post");
        var expected = reviewed.path("paths").path(path).path("post");

        assertThat(actual.path("operationId").asString()).isEqualTo("api124_post");
        assertThat(expected.path("operationId").asString()).isEqualTo("api124_post");
        assertThat(actual.path("responses").propertyNames())
                .containsExactlyInAnyOrderElementsOf(expected.path("responses").propertyNames());

        var reqSchema = resolveSchema(runtime, actual.path("requestBody").path("content").path("application/json").path("schema"));
        var expReqSchema = reviewed.path("components").path("schemas").path("ManagerDecisionRequest");
        assertThat(reqSchema.path("additionalProperties").asBoolean()).isFalse();
        assertThat(reqSchema.path("properties").propertyNames())
                .containsExactlyInAnyOrderElementsOf(expReqSchema.path("properties").propertyNames());
        var actualEnum = new HashSet<String>();
        reqSchema.path("properties").path("decision").path("enum").forEach(n -> actualEnum.add(n.asString()));
        var expectedEnum = new HashSet<String>();
        expReqSchema.path("properties").path("decision").path("enum").forEach(n -> expectedEnum.add(n.asString()));
        assertThat(actualEnum).containsExactlyInAnyOrder("FINAL_APPROVE", "RETURN_TO_STAFF", "RETURN_TO_DEVELOPER", "REJECT")
                .isEqualTo(expectedEnum);

        var success = actual.path("responses").path("200");
        assertThat(success.path("headers").propertyNames()).containsExactlyInAnyOrder("ETag", "X-Correlation-ID", "Cache-Control");
        var envelope = resolveSchema(runtime, success.path("content").path("application/json").path("schema"));
        assertThat(envelope.path("properties").propertyNames()).containsExactlyInAnyOrder("code", "message", "data");
    }

    private JsonNode resolveSchema(JsonNode document, JsonNode schema) {
        while (schema.has("$ref")) {
            schema = document.at(schema.path("$ref").asString().substring(1));
        }
        return schema;
    }
}
