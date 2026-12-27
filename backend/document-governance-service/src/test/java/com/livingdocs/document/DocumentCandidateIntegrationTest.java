package com.livingdocs.document;

import com.livingdocs.document.client.S01FreshSubmitAuthorizationClient;
import com.livingdocs.document.client.S01SubmitAuthorizationClient;
import com.livingdocs.document.client.S02SourceReviewValidator;
import com.livingdocs.document.controller.VersionEtags;
import com.livingdocs.document.dto.request.DocumentCandidateRequest;
import com.livingdocs.document.dto.request.DocumentCandidateRequest.*;
import com.livingdocs.document.model.AuthorizationDecision;
import com.livingdocs.document.model.ContentFormat;
import com.livingdocs.document.model.ContentHash;
import com.livingdocs.document.model.DocumentVersion;
import com.livingdocs.document.model.SourceReviewValidation;
import com.livingdocs.document.model.SubmitActorContext;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.json.JsonMapper;
import static com.livingdocs.document.ReviewApiIntegrationTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"spring.config.import=", "springdoc.api-docs.enabled=true"})
class DocumentCandidateIntegrationTest extends PostgresTestSupport {
    private static final String PATH = "/internal/v1/document-candidates";
    private static final String SOURCE = "backend/src/main/java/example/RouteProbeController.java";
    private static final String BASE = "a".repeat(40);
    private static final String HEAD = "b".repeat(40);
    private static final String SECTION = "# Probe endpoint\nGET /livingdocs/probe-v1\n\n";
    private static final String CONTROL = "# Control endpoint\nGET /livingdocs/unchanged\n";
    @LocalServerPort int port;
    @Autowired JsonMapper json;
    @MockitoBean S02SourceReviewValidator authority;
    @MockitoBean S01SubmitAuthorizationClient submitActor;
    @MockitoBean S01FreshSubmitAuthorizationClient freshSubmitAuthority;

    @BeforeEach void authorizeSource() {
        when(authority.validateCandidate(any(), any(), any())).thenAnswer(invocation -> {
            DocumentVersion v = invocation.getArgument(0);
            var now = Instant.now();
            return new SourceReviewValidation("candidate-source-test", v.tenantId(), v.workspaceId(),
                    v.id(), v.revision(), v.repositoryConnectionId(), v.sourceSha(), now.minusMillis(1),
                    now.plusSeconds(30), v.sourceTargetKind(), v.sourceTargetRef(), v.sourceConfigRevision(), "2");
        });
    }

    @Test void incompleteBehavioralEditsCannotTurnLiteralEvidenceIntoADraft() throws Exception {
        var f = fixture();
        var r = published(f, false);
        var p = r.patch();
        var mixed = new Patch(p.sectionPath(), p.chunkId(), p.chunkOrdinal(), p.baseSectionSha256(),
                p.replacementMarkdown(), p.claims(), List.of(new BehavioralEdit("Old.", "New.", List.of("evidence"))));
        var invalid = new DocumentCandidateRequest(r.operationId(), r.tenantId(), r.workspaceId(),
                r.repositoryConnectionId(), r.jobId(), r.attemptId(), r.executionId(), r.candidateId(), r.documentId(),
                r.publishedVersionId(), r.contentRevisionId(), r.contentHash(), r.bindingId(), r.claimId(),
                r.deadlineAt(), r.source(), r.evidence(), mixed);
        assertThat(send(f, invalid).get().body()).contains("SOURCE_EVIDENCE_INSUFFICIENT");
        assertThat(scalar("select count(*) from document.document_versions where document_id=?", f.document())).isEqualTo(1L);
    }

    @Test void concurrentReplayCommitsExactlyOneFullDraftAndAuditIncludingInheritedMapping() throws Exception {
        var f = fixture();
        var request = published(f, false);
        var first = send(f, request);
        var second = send(f, request);
        var created = first.get();
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
        assertThat(second.get().body()).isEqualTo(created.body());
        var conflict = new DocumentCandidateRequest(request.operationId(), request.tenantId(), request.workspaceId(),
                request.repositoryConnectionId(), request.jobId(), request.attemptId(), UUID.randomUUID(),
                request.candidateId(), request.documentId(), request.publishedVersionId(), request.contentRevisionId(),
                request.contentHash(), request.bindingId(), request.claimId(), request.deadlineAt(), request.source(),
                request.evidence(), request.patch());
        assertThat(send(f, conflict).get().statusCode()).isEqualTo(409);
        var receipt = lookup(f, request.operationId());
        assertThat(receipt.statusCode()).isEqualTo(200);
        var data = json.readTree(receipt.body()).path("data");
        UUID draft = UUID.fromString(data.path("draftVersionId").asString());
        assertThat(data.path("confidenceBand").asString()).isEqualTo("MEDIUM");
        assertThat(data.path("needsAttention").asBoolean()).isTrue();
        assertThat(scalar("select count(*) from document.document_versions where document_id=?", f.document())).isEqualTo(2L);
        assertThat(scalar("select state from document.document_versions where document_version_id=?", f.version())).isEqualTo("PUBLISHED");
        assertThat(scalar("select state from document.document_versions where document_version_id=?", draft)).isEqualTo("DRAFT");
        assertThat(scalar("select source_sha from document.document_versions where document_version_id=?", draft)).isEqualTo(HEAD);
        assertThat(scalar("select content_text from document.content_revisions where document_version_id=?", draft))
                .isEqualTo(SECTION.replace("probe-v1", "probe-v2") + CONTROL);
        assertThat(scalar("select actor_kind from document.content_revisions where document_version_id=?", draft))
                .isEqualTo("AI_EXECUTION");
        assertThat(scalar("select count(*) from document.content_revisions where document_version_id=? "
                + "and initiated_by_identity_id is null and provenance_verified", draft)).isEqualTo(1L);
        assertThat(scalar("select count(*) from document.source_links where document_version_id=?", draft)).isEqualTo(1L);
        assertThat(scalar("select count(*) from document.document_audits where document_version_id=? "
                + "and action='DOCUMENT_CANDIDATE_MATERIALIZED'", draft)).isEqualTo(1L);
        assertThat(lookup(fixture(), request.operationId()).statusCode()).isEqualTo(404);
    }

    @Test void invalidSectionHashRollsBackEveryWrite() throws Exception {
        var f = fixture();
        var request = published(f, true);
        var rejected = send(f, request).get();
        assertThat(rejected.statusCode()).as(rejected.body()).isEqualTo(422);
        assertThat(lookup(f, request.operationId()).statusCode()).isEqualTo(404);
        assertThat(scalar("select count(*) from document.document_versions where document_id=?", f.document())).isEqualTo(1L);
        assertThat(scalar("select count(*) from document.document_audits where document_id=? "
                + "and action='DOCUMENT_CANDIDATE_MATERIALIZED'", f.document())).isEqualTo(0L);
    }

    @Test void automaticDraftSubmitsUsingItsPersistedCandidateReceipt() throws Exception {
        var f = fixture();
        var draft = createDraft(f);
        var response = submit(f, draft);

        SubmitApiIntegrationTest.expect(response, 200, "DOCUMENT_SUBMITTED");
        assertThat(json.readTree(response.body()).path("data").path("reviewStage").asString()).isEqualTo("STAFF_REVIEW");
        assertThat(scalar("select count(*) from document.content_revisions where document_version_id=? "
                + "and provenance_verified and not identity_verified and initiated_by_identity_id is null", draft))
                .isEqualTo(1L);
    }

    @Test void automaticDraftCannotSubmitWithMismatchedOrMissingCandidateReceipt() throws Exception {
        var f = fixture();
        var draft = createDraft(f);
        // Corrupt only the receipt in the isolated test database to exercise both fail-closed cases.
        execute("update document.document_candidate_receipts set execution_id=? where draft_version_id=?",
                UUID.randomUUID(), draft);
        SubmitApiIntegrationTest.expect(submit(f, draft), 409, "PROVENANCE_INCOMPLETE");
        execute("delete from document.document_candidate_receipts where draft_version_id=?", draft);
        SubmitApiIntegrationTest.expect(submit(f, draft), 409, "PROVENANCE_INCOMPLETE");
        assertThat(scalar("select state from document.document_versions where document_version_id=?", draft)).isEqualTo("DRAFT");
    }

    @Test void springdocDescribesBothCandidateRoutesAsScopedWorkloadOperations() throws Exception {
        String user = ReviewCommentsApiIntegrationTest.tokenFor(fixture());
        var response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/v3/api-docs"))
                .header("Authorization", "Bearer " + user).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        var paths = json.readTree(response.body()).path("paths");
        var admission = paths.path(PATH).path("post");
        var read = paths.path(PATH + "/{operationId}").path("get");
        assertThat(admission.path("operationId").asString()).isEqualTo("api160_post");
        assertThat(read.path("operationId").asString()).isEqualTo("api161_get");
        assertThat(admission.path("security").get(0).has("serviceAuth")).isTrue();
        assertThat(read.path("security").get(0).has("serviceAuth")).isTrue();
    }

    private DocumentCandidateRequest published(Fixture f, boolean invalidSection) throws Exception {
        UUID content = UUID.randomUUID(), binding = UUID.randomUUID();
        execute("update document.document_versions set state='DRAFT', review_stage=null where document_version_id=?",
                f.version());
        String text = SECTION + CONTROL;
        String hash = ContentHash.digest(ContentFormat.MARKDOWN, text);
        execute("""
                insert into document.source_links(source_link_id,tenant_id,document_id,document_version_id,
                    repository_connection_id,source_path,symbol) values (?,?,?,?,?,?, 'probe')
                """, binding, f.tenant(), f.document(), f.version(), f.repository(), SOURCE);
        execute("""
                insert into document.source_mapping_assessments(tenant_id,document_id,document_version_id,
                    repository_connection_id,completeness,assessed_by_identity_id,authorization_decision_id)
                    values (?,?,?,?,'COMPLETE',?,?)
                """, f.tenant(), f.document(), f.version(), f.repository(), f.actor(), UUID.randomUUID());
        execute("""
                update document.document_versions set state='PUBLISHED', review_stage=null, published_at=now(),
                    source_sha=?,source_target_kind='TRACKED_BRANCH',source_target_ref='refs/heads/main',
                    source_config_revision='v1:1:1' where document_version_id=?
                """, BASE, f.version());
        execute("""
                insert into document.content_revisions(content_revision_id,tenant_id,document_version_id,
                    revision_no,content_ref,content_text,content_format,origin,actor_kind,actor_ref,
                    hash_algorithm,content_hash,provenance_verified,predecessor_id)
                values (?,?,?,2,'fixture',?,'MARKDOWN','SYSTEM_GENERATED','SYSTEM_OPERATION','fixture',?,?,true,
                    (select content_revision_id from document.content_revisions where document_version_id=? and revision_no=1))
                """, content, f.tenant(), f.version(), text, ContentHash.ALGORITHM, hash, f.version());
        execute("""
                insert into document.document_audits(tenant_id,document_id,document_version_id,workspace_id,
                    repository_connection_id,actor_ref,action,new_state,metadata)
                select ?,?,?,?,?,'fixture','DOCUMENT_PUBLISHED','PUBLISHED',
                    jsonb_build_object('contentRevisionId',cast(? as text),'newRevision',revision)
                from document.document_versions where document_version_id=?
                """, f.tenant(), f.document(), f.version(), f.workspace(), f.repository(), content, f.version());
        String sectionHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(SECTION.getBytes(StandardCharsets.UTF_8)));
        var evidence = new Evidence("BEHAVIOR_MISMATCH", "ld-dec-020-v1", "MEDIUM", new BigDecimal("0.70"),
                BigDecimal.ONE, new BigDecimal("0.25"), new BigDecimal("0.50"), "OLLAMA_LOCAL",
                "qwen2.5-coder:7b-instruct", "sha256:" + "a".repeat(64), "prompt-v1", "schema-v1", "index-v1");
        return new DocumentCandidateRequest(UUID.randomUUID(), f.tenant(), f.workspace(), f.repository(), UUID.randomUUID(),
                "test-attempt", UUID.randomUUID(), "candidate", f.document(), f.version(), content, hash, binding, "link:" + binding,
                Instant.now().plusSeconds(120),
                new Source("OFFICIAL_PROCESSING", "TRACKED_BRANCH", "refs/heads/main", HEAD, BASE, BASE,
                        "v1:1:1", 1, 1, 2, "10", "10"), evidence,
                new Patch(List.of("Probe endpoint"), UUID.randomUUID(), 0, invalidSection ? "0".repeat(64) : sectionHash,
                        SECTION.replace("probe-v1", "probe-v2"),
                        List.of(new Claim("evidence", SOURCE, "GET /livingdocs/probe-v1",
                                "/livingdocs/probe-v1", "/livingdocs/probe-v2"))));
    }

    private java.util.concurrent.CompletableFuture<HttpResponse<String>> send(Fixture f, DocumentCandidateRequest request)
            throws Exception {
        return HttpClient.newHttpClient().sendAsync(http(f, "POST", PATH, "document-candidate:write")
                .header("Content-Type", "application/json").header("Idempotency-Key", request.operationId().toString())
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(request))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private UUID createDraft(Fixture f) throws Exception {
        var response = send(f, published(f, false)).get();
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return UUID.fromString(json.readTree(response.body()).path("data").path("draftVersionId").asString());
    }

    private HttpResponse<String> submit(Fixture f, UUID draft) throws Exception {
        var grant = new SubmitActorContext.Grant(f.workspace(), Set.of("DEVELOPER"),
                Set.of("WORKSPACE_VIEW", "DOCUMENT_AUTHOR"), Set.of(f.repository()));
        when(submitActor.resolve(any())).thenReturn(new SubmitActorContext(f.actor(), f.tenant(), List.of(grant)));
        when(freshSubmitAuthority.requireAllowed(any(), any(), any())).thenReturn(new AuthorizationDecision(
                UUID.randomUUID(), "DOCUMENT_AUTHOR", f.tenant(), f.workspace(), f.repository(), 1L, Instant.now()));
        var target = new SubmitApiIntegrationTest.Draft(f.tenant(), f.workspace(), f.repository(), f.document(), draft, f.actor());
        return SubmitApiIntegrationTest.post(port, target, ReviewCommentsApiIntegrationTest.tokenFor(f), "{}",
                UUID.randomUUID().toString(), VersionEtags.format(draft, 0));
    }

    private HttpResponse<String> lookup(Fixture f, UUID operation) throws Exception {
        return HttpClient.newHttpClient().send(http(f, "GET", PATH + "/" + operation, "document-candidate:read").GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder http(Fixture f, String method, String path, String operation) throws Exception {
        var claims = new JWTClaimsSet.Builder().subject("workload:s03").issuer(ISSUER).audience("livingdocs-s04-internal")
                .issueTime(Date.from(Instant.now().minusSeconds(1))).expirationTime(Date.from(Instant.now().plusSeconds(59)))
                .claim("token_use", "service").claim("operation", operation).claim("http_method", method).claim("http_path", path)
                .claim("tenant_id", f.tenant().toString()).claim("workspace_id", f.workspace().toString())
                .claim("repository_connection_id", f.repository().toString()).claim("authz_revision", 1L)
                .claim("binding_revision", 1L).build();
        var token = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims);
        token.sign(new RSASSASigner(KEY));
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + token.serialize());
    }
}
