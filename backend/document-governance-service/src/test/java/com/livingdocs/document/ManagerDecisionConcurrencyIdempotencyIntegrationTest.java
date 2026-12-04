package com.livingdocs.document;

import com.livingdocs.document.controller.VersionEtags;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.import=", "spring.datasource.hikari.maximum-pool-size=2"})
@Import(ReviewSourceValidationTestConfiguration.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ManagerDecisionConcurrencyIdempotencyIntegrationTest extends PostgresTestSupport {
    @LocalServerPort
    int port;

    @Autowired
    JsonMapper json;

    @Autowired
    ReviewSourceValidationTestConfiguration.TestValidator sourceValidator;

    final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> decide(UUID versionId, String token, String body, String key, String etag) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/document-versions/" + versionId + "/manager-decisions"))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("X-Correlation-ID", "liv-180-conc")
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

    private void assertProblem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/problem+json");
        assertThat(json.readTree(response.body()).path("code").asString()).isEqualTo(code);
    }

    @Test
    void ifMatchAndIdempotencyKeyHeaders_areStrictlyValidated() throws Exception {
        var f = fixture();
        String managerToken = token(f.manager());
        String body = "{\"decision\":\"FINAL_APPROVE\"}";

        assertProblem(decide(f.version(), managerToken, body, "k-1", null), 428, "PRECONDITION_REQUIRED");
        assertProblem(decide(f.version(), managerToken, body, "k-1", "   "), 428, "PRECONDITION_REQUIRED");
        assertProblem(decide(f.version(), managerToken, body, "k-1", "W/\"" + f.version() + ":revision-0\""), 400, "INVALID_IF_MATCH");
        assertProblem(decide(f.version(), managerToken, body, "k-1", "not-an-etag"), 400, "INVALID_IF_MATCH");

        assertProblem(decide(f.version(), managerToken, body, "k-1", VersionEtags.format(UUID.randomUUID(), 0)), 412, "REVISION_CONFLICT");
        assertProblem(decide(f.version(), managerToken, body, "k-1", VersionEtags.format(f.version(), 9)), 412, "REVISION_CONFLICT");

        String validEtag = VersionEtags.format(f.version(), 0);
        assertProblem(decide(f.version(), managerToken, body, null, validEtag), 400, "INVALID_REQUEST");
        assertProblem(decide(f.version(), managerToken, body, "bad key with spaces", validEtag), 400, "INVALID_REQUEST");
        assertProblem(decide(f.version(), managerToken, body, "x".repeat(129), validEtag), 400, "INVALID_REQUEST");

        // Context-hashed ETag from API-123 / API-116 format is accepted.
        String contextEtag = "\"" + f.version() + ":revision-0:context-" + "a".repeat(64) + "\"";
        var ok = decide(f.version(), managerToken, body, "ctx-etag-ok", contextEtag);
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(ok.headers().firstValue("ETag")).contains(VersionEtags.format(f.version(), 1));
    }

    @Test
    void exactReplay_returnsOriginalEnvelopeAndEtagWithoutCallingS02OrMutatingDbEvenAfterSubsequentTransition() throws Exception {
        var f = fixture();
        String managerToken = token(f.manager());
        String payload = json.writeValueAsString(Map.of(
                "decision", "RETURN_TO_STAFF",
                "reason", "Clarify rollback procedure",
                "evidenceRefs", List.of(f.evidence())));

        var first = decide(f.version(), managerToken, payload, "replay-key-1", VersionEtags.format(f.version(), 0));
        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        String originalEtag = first.headers().firstValue("ETag").orElseThrow();

        // Staff PASS moves version forward to revision 2 (IN_REVIEW / MANAGER_APPROVAL).
        var staffPass = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/document-versions/" + f.version() + "/staff-decisions"))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token(f.staff()))
                .header("If-Match", VersionEtags.format(f.version(), 1))
                .header("Idempotency-Key", "staff-pass-after-return")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("decision", "PASS", "evidenceRefs", List.of(f.evidence())))))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertThat(staffPass.statusCode()).isEqualTo(200);

        int s02Before = sourceValidator.calls(f.version());
        var replay = decide(f.version(), managerToken, payload, "replay-key-1", VersionEtags.format(f.version(), 0));
        assertThat(replay.statusCode()).as(replay.body()).isEqualTo(200);
        assertThat(replay.body()).isEqualTo(first.body());
        assertThat(replay.headers().firstValue("ETag")).contains(originalEtag);
        assertThat(sourceValidator.calls(f.version())).isEqualTo(s02Before);
        assertThat(scalar("SELECT count(*) FROM document.approval_decisions WHERE document_version_id=?", f.version())).isEqualTo(1L);

        // Exact replay still requires fresh S01 ALLOW.
        ReviewAuthorityTestServer.FRESH_DECISIONS.put(f.manager(), "DENY");
        assertProblem(decide(f.version(), managerToken, payload, "replay-key-1", VersionEtags.format(f.version(), 0)),
                403, "APPROVAL_FORBIDDEN");
    }

    @Test
    void idempotencyConflictAndMissingReplaySnapshot_failClosed() throws Exception {
        var f = fixture();
        UUID evidence2 = UUID.randomUUID();
        execute("INSERT INTO document.document_evidence_refs(document_evidence_id,tenant_id,document_version_id,evidence_type,source_ref) VALUES (?,?,?,'SOURCE','git://sha/2')",
                evidence2, f.tenant(), f.version());

        String managerToken = token(f.manager());
        String original = json.writeValueAsString(Map.of(
                "decision", "FINAL_APPROVE",
                "reason", "Approved",
                "evidenceRefs", List.of(f.evidence(), evidence2)));
        assertThat(decide(f.version(), managerToken, original, "idem-conflict-key", VersionEtags.format(f.version(), 0)).statusCode())
                .isEqualTo(200);

        // Changed decision
        assertProblem(decide(f.version(), managerToken,
                json.writeValueAsString(Map.of("decision", "REJECT", "reason", "Approved", "evidenceRefs", List.of(f.evidence(), evidence2))),
                "idem-conflict-key", VersionEtags.format(f.version(), 0)), 409, "IDEMPOTENCY_CONFLICT");

        // Changed reason
        assertProblem(decide(f.version(), managerToken,
                json.writeValueAsString(Map.of("decision", "FINAL_APPROVE", "reason", "Different", "evidenceRefs", List.of(f.evidence(), evidence2))),
                "idem-conflict-key", VersionEtags.format(f.version(), 0)), 409, "IDEMPOTENCY_CONFLICT");

        // Changed evidenceRefs order
        assertProblem(decide(f.version(), managerToken,
                json.writeValueAsString(Map.of("decision", "FINAL_APPROVE", "reason", "Approved", "evidenceRefs", List.of(evidence2, f.evidence()))),
                "idem-conflict-key", VersionEtags.format(f.version(), 0)), 409, "IDEMPOTENCY_CONFLICT");

        // Changed expectedRevision (If-Match)
        assertProblem(decide(f.version(), managerToken, original, "idem-conflict-key", VersionEtags.format(f.version(), 1)),
                409, "IDEMPOTENCY_CONFLICT");

        // Missing response_snapshot on replay -> 409 REPLAY_SNAPSHOT_UNAVAILABLE
        execute("UPDATE document.approval_decisions SET response_snapshot=NULL WHERE document_version_id=?", f.version());
        assertProblem(decide(f.version(), managerToken, original, "idem-conflict-key", VersionEtags.format(f.version(), 0)),
                409, "REPLAY_SNAPSHOT_UNAVAILABLE");
    }

    @Test
    void concurrentMutationDuringS01HttpCall_returns412WithoutWriting() throws Exception {
        var f = fixture();
        ReviewAuthorityTestServer.AFTER_EVALUATION.put(f.manager(), () -> {
            try {
                execute("UPDATE document.document_versions SET revision=revision+1 WHERE document_version_id=?", f.version());
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        assertProblem(decide(f.version(), token(f.manager()), "{\"decision\":\"FINAL_APPROVE\"}", "race-s01", VersionEtags.format(f.version(), 0)),
                412, "REVISION_CONFLICT");
        assertThat(scalar("SELECT count(*) FROM document.approval_decisions WHERE document_version_id=?", f.version())).isEqualTo(0L);
        assertThat(scalar("SELECT count(*) FROM document.document_audits WHERE document_version_id=?", f.version())).isEqualTo(0L);
    }

    @Test
    void concurrentRequestsWithDistinctKeys_commitExactlyOnceAndRejectLoser() throws Exception {
        var f = fixture();
        UUID manager2 = UUID.randomUUID();
        grantManager(manager2, f.tenant(), f.workspace(), List.of(f.repository()));
        String token1 = token(f.manager());
        String token2 = token(manager2);
        String etag = VersionEtags.format(f.version(), 0);

        try (var pool = Executors.newFixedThreadPool(2)) {
            var barrier = new CyclicBarrier(2);
            List<Callable<HttpResponse<String>>> tasks = List.of(
                    () -> {
                        barrier.await();
                        return decide(f.version(), token1, "{\"decision\":\"FINAL_APPROVE\"}", "race-distinct-1", etag);
                    },
                    () -> {
                        barrier.await();
                        return decide(f.version(), token2, "{\"decision\":\"FINAL_APPROVE\"}", "race-distinct-2", etag);
                    });
            List<Future<HttpResponse<String>>> futures = pool.invokeAll(tasks);
            List<Integer> statuses = new ArrayList<>();
            for (var future : futures) {
                statuses.add(future.get().statusCode());
            }
            assertThat(statuses).containsExactlyInAnyOrder(200, 412);
        }

        assertThat(scalar("SELECT state || '|' || revision FROM document.document_versions WHERE document_version_id=?", f.version()))
                .isEqualTo("APPROVED|1");
        assertThat(scalar("SELECT count(*) FROM document.approval_decisions WHERE document_version_id=?", f.version())).isEqualTo(1L);
        assertThat(scalar("SELECT count(*) FROM document.document_audits WHERE document_version_id=?", f.version())).isEqualTo(1L);
    }

    @Test
    void concurrentRequestsWithIdenticalKey_remainConsistentWithSinglePersistedDecision() throws Exception {
        var f = fixture();
        String managerToken = token(f.manager());
        String etag = VersionEtags.format(f.version(), 0);

        try (var pool = Executors.newFixedThreadPool(2)) {
            var barrier = new CyclicBarrier(2);
            List<Callable<HttpResponse<String>>> tasks = List.of(
                    () -> {
                        barrier.await();
                        return decide(f.version(), managerToken, "{\"decision\":\"FINAL_APPROVE\"}", "race-same-key", etag);
                    },
                    () -> {
                        barrier.await();
                        return decide(f.version(), managerToken, "{\"decision\":\"FINAL_APPROVE\"}", "race-same-key", etag);
                    });
            List<Future<HttpResponse<String>>> futures = pool.invokeAll(tasks);
            List<HttpResponse<String>> responses = new ArrayList<>();
            for (var future : futures) {
                responses.add(future.get());
            }
            assertThat(responses).allSatisfy(r -> assertThat(r.statusCode()).isIn(200, 409));
            assertThat(responses).anySatisfy(r -> assertThat(r.statusCode()).isEqualTo(200));
            if (responses.get(0).statusCode() == 200 && responses.get(1).statusCode() == 200) {
                assertThat(responses.get(0).body()).isEqualTo(responses.get(1).body());
            }
        }

        assertThat(scalar("SELECT state || '|' || revision FROM document.document_versions WHERE document_version_id=?", f.version()))
                .isEqualTo("APPROVED|1");
        assertThat(scalar("SELECT count(*) FROM document.approval_decisions WHERE document_version_id=?", f.version())).isEqualTo(1L);
        assertThat(scalar("SELECT count(*) FROM document.document_audits WHERE document_version_id=?", f.version())).isEqualTo(1L);
    }
}
