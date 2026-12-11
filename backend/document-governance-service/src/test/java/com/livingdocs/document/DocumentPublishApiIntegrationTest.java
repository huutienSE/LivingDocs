package com.livingdocs.document;

import com.livingdocs.document.controller.VersionEtags;
import com.livingdocs.document.model.SourceReviewValidation;
import java.net.URI;
import java.net.http.*;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import tools.jackson.databind.json.JsonMapper;

import static com.livingdocs.document.ManagerDecisionApiIntegrationTest.*;
import static com.livingdocs.document.ReviewApiIntegrationTest.execute;
import static com.livingdocs.document.ReviewApiIntegrationTest.scalar;
import static com.livingdocs.document.ReviewAuthorityTestServer.FRESH_DECISIONS;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"springdoc.api-docs.enabled=true", "spring.config.import="})
@Import(ReviewSourceValidationTestConfiguration.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DocumentPublishApiIntegrationTest extends PostgresTestSupport {
    @LocalServerPort int port;
    @Autowired JsonMapper json;
    @Autowired ReviewSourceValidationTestConfiguration.TestValidator source;
    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void publishesApprovedContentAndCommitsReceiptAuditAndVersion() throws Exception {
        var f = approved();
        var request = publish(f, "publish", etag(f, 1), "{}");
        var response = send(request);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(response.headers().firstValue("ETag")).contains(etag(f, 2));
        var envelope = json.readTree(response.body());
        assertThat(envelope.path("code").asString()).isEqualTo("DOCUMENT_PUBLISHED");
        var data = envelope.path("data");
        assertThat(data.path("state").asString()).isEqualTo("PUBLISHED");
        assertThat(data.path("reviewStage").isNull()).isTrue();
        assertThat(data.path("versionId").asString()).isEqualTo(f.version().toString());
        assertThat(data.path("revision").asLong()).isEqualTo(2);
        assertThat(data.path("sourceBinding").path("headSha").asString()).isEqualTo(SHA_A);
        assertThat(data.path("publishedAt").asString()).isNotBlank();
        assertThat(snapshot(f.version())).isEqualTo("PUBLISHED||2|1|2");
        assertThat(scalar("SELECT count(*) FROM document.document_versions WHERE document_version_id=? AND published_at IS NOT NULL", f.version())).isEqualTo(1L);
        assertThat(scalar("SELECT count(*) FROM document.publish_receipts WHERE document_version_id=?", f.version())).isEqualTo(1L);
        assertThat(scalar("SELECT response->>'etag' FROM document.publish_receipts WHERE document_version_id=?", f.version()))
                .isEqualTo(etag(f, 2));
        assertThat(scalar("""
            SELECT count(*) FROM document.document_audits a
            JOIN document.content_revisions c ON c.document_version_id=a.document_version_id
            WHERE a.document_version_id=? AND a.action='MANAGER_FINAL_APPROVE'
              AND a.metadata->>'contentRevisionId'=c.content_revision_id::text
            """, f.version())).isEqualTo(1L);
        assertThat(scalar("SELECT metadata->'sourceValidation'->>'sourceRevision' FROM document.document_audits WHERE document_version_id=? AND action='DOCUMENT_PUBLISHED'", f.version())).isEqualTo("1");
    }

    @Test
    void rejectsUnauthorizedWrongStateAndMissingApprovalWithoutWrites() throws Exception {
        for (String state : new String[]{"DRAFT", "REJECTED", "NEEDS_REVALIDATION", "SUPERSEDED", "APPROVED"}) {
            var f = fixture(state, null, SHA_A);
            problem(send(publish(f, "bad-state", etag(f, 0), "{}")), 409, "STATE_TRANSITION_FORBIDDEN");
            assertThat(snapshot(f.version())).isEqualTo(state + "||0|0|0");
        }
        var f = approved();
        FRESH_DECISIONS.put(f.manager(), "DENY");
        problem(send(publish(f, "denied", etag(f, 1), "{}")), 403, "PUBLISH_FORBIDDEN");
        assertThat(snapshot(f.version())).isEqualTo("APPROVED||1|1|1");
    }

    @Test
    void cannotPublishContentAppendedAfterFinalApproval() throws Exception {
        var f = approved();
        execute("""
            INSERT INTO document.content_revisions(tenant_id, document_version_id, revision_no,
                content_ref, content_text, content_format, editor_identity_id)
            VALUES (?, ?, 2, 'draft/2', 'Different content', 'TEXT', ?)
            """, f.tenant(), f.version(), f.author());
        problem(send(publish(f, "different-content", etag(f, 1), "{}")), 409, "STATE_TRANSITION_FORBIDDEN");
        assertThat(snapshot(f.version())).isEqualTo("APPROVED||1|1|1");
    }

    @Test
    void sourceGenerationAndFreshnessBlockEvenWhenShaMatches() throws Exception {
        var f = approved();
        source.overrides.put(f.version(), version -> proof(version, "2", Instant.now()));
        problem(send(publish(f, "generation", etag(f, 1), "{}")), 409, "SOURCE_CHANGED_REVALIDATION_REQUIRED");
        source.overrides.put(f.version(), version -> proof(version, "1", Instant.now().minusSeconds(40)));
        problem(send(publish(f, "expired", etag(f, 1), "{}")), 503, "SOURCE_VALIDATION_UNAVAILABLE");
        assertThat(snapshot(f.version())).isEqualTo("APPROVED||1|1|1");
    }

    @Test
    void confirmedStaleShaRecordsRevalidationOnceAndReplaysTheConflict() throws Exception {
        var f = approved();
        source.overrides.put(f.version(), version -> {
            throw new com.livingdocs.document.exception.SourceChangedException(true);
        });
        var request = publish(f, "stale", etag(f, 1), "{}");
        var blocked = send(request);
        problem(blocked, 409, "SOURCE_CHANGED_REVALIDATION_REQUIRED");
        assertThat(snapshot(f.version())).isEqualTo("NEEDS_REVALIDATION||2|1|2");
        assertThat(scalar("SELECT source_sha FROM document.document_versions WHERE document_version_id=?", f.version())).isEqualTo(SHA_A);
        assertThat(scalar("SELECT metadata->>'priorCheckpoint' FROM document.document_audits WHERE document_version_id=? AND action='PUBLISH_SOURCE_STALE'", f.version())).isEqualTo("APPROVED");
        assertThat(send(request).body()).isEqualTo(blocked.body());
        assertThat(snapshot(f.version())).isEqualTo("NEEDS_REVALIDATION||2|1|2");
    }

    @Test
    void concurrentNewRequestsAndReplayRespectKeyAndCurrentAuthorization() throws Exception {
        var f = approved();
        problem(send(publish(f, "missing-etag", null, "{}")), 428, "PRECONDITION_REQUIRED");
        problem(send(publish(f, "invalid-etag", "*", "{}")), 400, "INVALID_IF_MATCH");
        problem(send(publish(f, "invalid-body", etag(f, 1), "{\"headSha\":\"ignored\"}")), 400, "INVALID_REQUEST");
        var a = publish(f, "first", etag(f, 1), "{}");
        var b = publish(f, "second", etag(f, 1), "{}");
        var pendingA = http.sendAsync(a, HttpResponse.BodyHandlers.ofString());
        var pendingB = http.sendAsync(b, HttpResponse.BodyHandlers.ofString());
        var first = pendingA.get(20, java.util.concurrent.TimeUnit.SECONDS);
        var second = pendingB.get(20, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(java.util.List.of(first.statusCode(), second.statusCode())).containsExactlyInAnyOrder(200, 412);
        var successfulRequest = first.statusCode() == 200 ? a : b;
        var successfulResponse = first.statusCode() == 200 ? first : second;
        var replay = send(successfulRequest);
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(replay.body()).isEqualTo(successfulResponse.body());
        assertThat(replay.headers().firstValue("ETag")).isEqualTo(successfulResponse.headers().firstValue("ETag"));
        problem(send(publish(f, successfulRequest.headers().firstValue("Idempotency-Key").orElseThrow(),
            etag(f, 2), "{}")), 409, "IDEMPOTENCY_CONFLICT");
        FRESH_DECISIONS.put(f.manager(), "DENY");
        problem(send(successfulRequest), 403, "PUBLISH_FORBIDDEN");
        assertThat(snapshot(f.version())).isEqualTo("PUBLISHED||2|1|2");
    }

    @Test
    void runtimeOpenApiPublishesConcreteRequestResponseAndProblemShapes() throws Exception {
        var f = fixture();
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v3/api-docs"))
                .header("Authorization", "Bearer " + token(f.manager())).GET().build();
        var response = send(request);
        assertThat(response.statusCode()).isEqualTo(200);
        var openApi = json.readTree(response.body());
        var operation = openApi.path("paths").path("/api/v1/document-versions/{versionId}/publish").path("post");
        var requestSchema = operation.path("requestBody").path("content").path("application/json").path("schema");
        if (requestSchema.has("$ref")) {
            assertThat(requestSchema.path("$ref").asString()).endsWith("/PublishRequest");
            requestSchema = openApi.path("components").path("schemas").path("PublishRequest");
        }
        assertThat(requestSchema.path("type").asString()).isEqualTo("object");
        assertThat(requestSchema.path("additionalProperties").isBoolean()).isTrue();
        assertThat(requestSchema.path("additionalProperties").asBoolean()).isFalse();
        var schemas = openApi.path("components").path("schemas");
        var successRef = operation.path("responses").path("200").path("content").path("application/json")
                .path("schema").path("$ref").asString();
        assertThat(successRef).startsWith("#/components/schemas/");
        var envelope = schemas.path(successRef.substring(successRef.lastIndexOf('/') + 1));
        assertThat(envelope.path("properties").propertyNames()).containsExactlyInAnyOrder("code", "message", "data");
        assertThat(envelope.path("properties").path("data").path("$ref").asString())
                .endsWith("/PublishedDocumentVersionView");
        assertThat(operation.path("responses").path("503").path("content").path("application/problem+json").path("schema").path("$ref").asString())
                .endsWith("/PublishProblem");
        var published = schemas.path("PublishedDocumentVersionView").path("properties");
        assertThat(published.has("publishedAt")).isTrue();
        assertThat(published.path("state").path("enum").size()).isEqualTo(1);
        assertThat(published.path("state").path("enum").get(0).asString()).isEqualTo("PUBLISHED");
        var stage = published.path("reviewStage");
        assertThat(stage.path("nullable").asBoolean()).isTrue();
        assertThat(stage.path("enum").size()).isEqualTo(1);
        assertThat(stage.path("enum").get(0).isNull()).isTrue();
        assertThat(envelope.path("properties").path("code").path("enum").get(0).asString()).isEqualTo("DOCUMENT_PUBLISHED");
    }

    @Test
    void requestRetriesWithSameKeyAfterVersionLockTimesOut() throws Exception {
        var f = approved();
        var request = publish(f, "busy", etag(f, 1), "{}");
        try (var db = admin()) {
            db.setAutoCommit(false);
            try (var lock = db.prepareStatement("SELECT 1 FROM document.document_versions WHERE document_version_id=? FOR UPDATE")) {
                lock.setObject(1, f.version());
                try (var held = lock.executeQuery()) {
                    assertThat(held.next()).isTrue();
                    problem(send(request), 503, "PUBLISH_BUSY");
                }
            } finally {
                db.rollback();
            }
        }
        assertThat(snapshot(f.version())).isEqualTo("APPROVED||1|1|1");
        assertThat(send(request).statusCode()).isEqualTo(200);
    }

    @Test
    void receiptFailureRollsBackTheVersionAndAuditThenRetrySucceeds() throws Exception {
        var f = approved();
        String constraint = "test_receipt_" + f.version().toString().replace("-", "");
        execute("ALTER TABLE document.publish_receipts ADD CONSTRAINT " + constraint
            + " CHECK (document_version_id <> '" + f.version() + "'::uuid)");
        var request = publish(f, "retry", etag(f, 1), "{}");
        try {
            problem(send(request), 500, "PERSISTENCE_ERROR");
            assertThat(snapshot(f.version())).isEqualTo("APPROVED||1|1|1");
            assertThat(scalar("SELECT count(*) FROM document.publish_receipts WHERE document_version_id=?", f.version())).isEqualTo(0L);
        } finally {
            execute("ALTER TABLE document.publish_receipts DROP CONSTRAINT " + constraint);
        }
        assertThat(send(request).statusCode()).isEqualTo(200);
    }

    private Fixture approved() throws Exception {
        var f = fixture();
        execute("""
            UPDATE document.content_revisions SET content_text='Reviewed content', content_format='TEXT'
            WHERE document_version_id=?
            """, f.version());
        source.overrides.put(f.version(), version -> proof(version, "1", Instant.now()));
        var decision = json.writeValueAsString(Map.of("decision", "FINAL_APPROVE",
            "reason", "Verified source", "evidenceRefs", java.util.List.of(f.evidence())));
        var response = send(request(f, "manager-decisions", "test-approval", etag(f, 0), decision));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return f;
    }

    private SourceReviewValidation proof(com.livingdocs.document.model.DocumentVersion v, String generation, Instant now) {
        return new SourceReviewValidation("validation-" + v.revision(), v.tenantId(), v.workspaceId(), v.id(),
            v.revision(), v.repositoryConnectionId(), v.sourceSha(), now, now.plusSeconds(25),
            v.sourceTargetKind(), v.sourceTargetRef(), v.sourceConfigRevision(), generation);
    }

    private HttpRequest publish(Fixture f, String key, String etag, String body) throws Exception {
        return request(f, "publish", key, etag, body);
    }

    private HttpRequest request(Fixture f, String action, String key, String etag, String body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
            + "/api/v1/document-versions/" + f.version() + "/" + action))
            .header("Content-Type", "application/json").header("Accept", "application/json, application/problem+json")
            .header("Authorization", "Bearer " + token(f.manager())).header("Idempotency-Key", key);
        if (etag != null) builder.header("If-Match", etag);
        return builder.POST(HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private void problem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/problem+json");
        assertThat(json.readTree(response.body()).path("code").asString()).isEqualTo(code);
    }

    private String etag(Fixture f, long revision) { return VersionEtags.format(f.version(), revision); }
}
