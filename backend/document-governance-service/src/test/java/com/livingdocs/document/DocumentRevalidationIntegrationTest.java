package com.livingdocs.document;

import com.livingdocs.document.controller.VersionEtags;
import com.livingdocs.document.exception.SourceChangedException;
import com.livingdocs.document.kafka.DocumentOutboxRelay;
import com.livingdocs.document.model.SourceReviewValidation;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

import static com.livingdocs.document.ManagerDecisionApiIntegrationTest.*;
import static com.livingdocs.document.ReviewApiIntegrationTest.execute;
import static com.livingdocs.document.ReviewApiIntegrationTest.scalar;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.import=", "livingdocs.revalidation.enabled=true", "livingdocs.s03.allow-insecure-http=true",
        "livingdocs.source-resolve.allow-insecure-http=true", "livingdocs.outbox.enabled=true",
        "livingdocs.outbox.poll-delay-ms=3600000", "spring.kafka.producer.properties.max.block.ms=1500",
        "spring.kafka.producer.properties.request.timeout.ms=1000", "spring.kafka.producer.properties.delivery.timeout.ms=2500"})
@Import(ReviewSourceValidationTestConfiguration.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DocumentRevalidationIntegrationTest extends PostgresTestSupport {
    private static final String TOPIC = "livingdocs.document.events.v1";
    private static final String SHA_C = "c".repeat(40);
    private static final RevalidationTestServer UPSTREAM = new RevalidationTestServer();
    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.2");

    @DynamicPropertySource
    static void endpoints(DynamicPropertyRegistry properties) {
        KAFKA.start();
        properties.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        properties.add("livingdocs.source-resolve.uri", () -> UPSTREAM.uri("/internal/v1/source/resolve"));
        properties.add("livingdocs.s03.revalidation-uri", () -> UPSTREAM.uri("/internal/v1/revalidation/impact"));
    }

    @AfterAll static void stop() {
        UPSTREAM.close();
        KAFKA.stop();
    }

    @LocalServerPort int port;
    @Autowired JsonMapper json;
    @Autowired ReviewSourceValidationTestConfiguration.TestValidator source;
    @Autowired DocumentOutboxRelay relay;
    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void repeatedStaleGuardsRequireContiguousProofAndKeepApprovedContent() throws Exception {
        var f = approved("PR", "131", "src/Foo.java");
        stale(f, 1, SHA_B);
        var response = revalidate(f, 2);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.headers().firstValue("ETag")).contains(VersionEtags.format(f.version(), 3));
        var data = json.readTree(response.body()).path("data");
        assertThat(data.path("priorStage").asString()).isEqualTo("APPROVED");
        assertThat(data.path("resultingState").asString()).isEqualTo("APPROVED");
        assertThat(data.path("resultingReviewStage").isNull()).isTrue();
        assertThat(data.path("evaluatedHeadSha").asString()).isEqualTo(SHA_B);
        assertThat(data.path("evidenceStatus").asString()).isEqualTo("VERIFIED");
        assertThat(data.path("outcome").asString()).isEqualTo("NO_RELEVANT_IMPACT");
        assertThat(scalar("SELECT source_sha FROM document.document_versions WHERE document_version_id=?", f.version()))
                .isEqualTo(SHA_B);
        var request = UPSTREAM.requests.get(f.repository());
        assertThat(request.path("boundSha").asString()).isEqualTo(SHA_A);
        assertThat(request.path("targetKind").asString()).isEqualTo("PULL_REQUEST");
        assertThat(request.path("targetRef").asString()).isEqualTo("refs/pull/131/head");
        assertThat(request.path("sourceLinks").size()).isEqualTo(1);
        assertThat(request.path("sourceLinks").get(0).path("sectionRef").asString()).isEqualTo("intro");

        stale(f, 3, SHA_C);
        assertThat(revalidate(f, 4).statusCode()).isEqualTo(200);
        var published = publish(f, 5);
        assertThat(published.statusCode()).as(published.body()).isEqualTo(200);
        assertThat(publish(f, 5).body()).isEqualTo(published.body());
        assertThat(snapshot(f.version())).isEqualTo("PUBLISHED||6|1|6");
        assertThat(outboxCount(f)).isOne();
        var payload = payload(f);
        assertThat(payload.path("boundSourceSha").asString()).isEqualTo(SHA_C);
        assertThat(payload.path("targetKind").asString()).isEqualTo("PULL_REQUEST");
        assertThat(payload.path("targetRef").asString()).isEqualTo("refs/pull/131/head");
        assertThat(payload.path("sourceLinks")).isEqualTo(request.path("sourceLinks"));
        assertThat(payload.path("documentVersion").isIntegralNumber()).isTrue();
        assertThat(payload.path("documentVersion").asInt()).isOne();
        assertThat(payload.path("aggregateRevision").asLong()).isOne();
        assertThat(scalar("""
                SELECT count(*) FROM document.revalidation_records r JOIN document.document_audits a
                  ON a.document_version_id=r.document_version_id AND a.action='MANAGER_FINAL_APPROVE'
                WHERE r.document_version_id=? AND r.content_revision_id::text=a.metadata->>'contentRevisionId'
                  AND r.evidence_status='VERIFIED' AND r.resulting_revision=r.prior_revision+1
                """, f.version())).isEqualTo(2L);
        assertTenantIsolation(f);
    }

    @Test
    void partialRejectedUnavailableAndRelevantImpactNeverRestoreOrAdvanceTheVersion() throws Exception {
        var f = approved("TRACKED_BRANCH", "main", "src/Foo.java");
        assertThat(revalidate(f, 1).statusCode()).isEqualTo(409);
        stale(f, 1, SHA_B);
        assertThat(revalidate(f, 1).statusCode()).isEqualTo(412);
        assertThat(post(f, "revalidations", null, null, "").statusCode()).isEqualTo(428);
        ReviewAuthorityTestServer.FRESH_DECISIONS.put(f.manager(), "DENY");
        assertThat(revalidate(f, 2).statusCode()).isEqualTo(403);
        assertThat(UPSTREAM.requests).doesNotContainKey(f.repository());
        ReviewAuthorityTestServer.FRESH_DECISIONS.put(f.manager(), "ALLOW");
        for (String mode : List.of("INCONCLUSIVE", "PARTIAL", "REJECTED", "DOWN", "WRONG_HEAD")) {
            UPSTREAM.responses.put(f.repository(), mode);
            var response = revalidate(f, 2);
            assertThat(response.statusCode()).as(mode + response.body()).isEqualTo(503);
            assertThat(response.body()).doesNotContain("127.0.0.1", "Bearer", "test-only-workload-secret");
            assertThat(snapshot(f.version())).isEqualTo("NEEDS_REVALIDATION||2|1|2");
        }
        assertThat(scalar("SELECT count(*) FROM document.revalidation_records WHERE document_version_id=?", f.version()))
                .isEqualTo(0L);
        UPSTREAM.responses.put(f.repository(), "RELEVANT_IMPACT");
        var blocked = revalidate(f, 2);
        assertThat(blocked.statusCode()).as(blocked.body()).isEqualTo(200);
        assertThat(blocked.body()).contains("DOCUMENT_REVALIDATION_BLOCKED", "RELEVANT_IMPACT", "NEEDS_REVALIDATION");
        assertThat(snapshot(f.version())).isEqualTo("NEEDS_REVALIDATION||2|1|3");
        assertThat(outboxCount(f)).isZero();
        UPSTREAM.responses.remove(f.repository());
        assertThat(revalidate(f, 2).statusCode()).isEqualTo(200);
        assertThat(UPSTREAM.requests.get(f.repository()).path("targetRef").asString()).isEqualTo("refs/heads/main");
        assertThat(publish(f, 3).statusCode()).isEqualTo(200);
        assertThat(payload(f).path("targetRef").asString()).isEqualTo("refs/heads/main");
    }

    @Test
    void restoresThePriorReviewStageWithItsOwnScopedAuthorization() throws Exception {
        for (var entry : Map.of("DRAFT", "DOCUMENT_AUTHOR", "STAFF_REVIEW", "DOCUMENT_STAFF_REVIEW",
                "MANAGER_APPROVAL", "DOCUMENT_FINAL_APPROVE").entrySet()) {
            var f = fixture("NEEDS_REVALIDATION", null, SHA_A);
            var stage = entry.getKey();
            var previous = "DRAFT".equals(stage) ? "DRAFT" : "IN_REVIEW";
            execute("""
                    INSERT INTO document.document_audits(tenant_id, document_id, document_version_id, workspace_id,
                        repository_connection_id, actor_ref, action, previous_state, new_state, source_sha, metadata)
                    VALUES (?,?,?,?,?,?,'SOURCE_STALE',?,'NEEDS_REVALIDATION',?,
                            jsonb_build_object('priorCheckpoint',cast(? as text),'newRevision',0))
                    """, f.tenant(), f.document(), f.version(), f.workspace(), f.repository(), f.manager().toString(),
                    previous, SHA_A, stage);
            current(f, SHA_A);
            var restored = revalidate(f, 0);
            assertThat(restored.statusCode()).as(restored.body()).isEqualTo(200);
            assertThat(snapshot(f.version())).isEqualTo(previous + "|" + ("DRAFT".equals(stage) ? "" : stage) + "|1|0|2");
            assertThat(scalar("""
                    SELECT metadata->'authorization'->>'action' FROM document.document_audits
                    WHERE document_version_id=? AND action='DOCUMENT_REVALIDATED'
                    """, f.version())).isEqualTo(entry.getValue());
        }
    }

    @Test
    void movedHeadDuringImpactEvaluationAndConcurrentRevisionBothFailClosed() throws Exception {
        var f = approved("TRACKED_BRANCH", "refs/heads/main", "src/Foo.java");
        stale(f, 1, SHA_B);
        current(f, SHA_C);
        UPSTREAM.heads.put(f.repository(), SHA_B);
        assertThat(revalidate(f, 2).statusCode()).isEqualTo(409);
        assertThat(snapshot(f.version())).isEqualTo("NEEDS_REVALIDATION||2|1|2");
        current(f, SHA_C);
        ReviewAuthorityTestServer.AFTER_EVALUATION.put(f.manager(), () -> {
            try {
                execute("UPDATE document.document_versions SET revision=revision+1 WHERE document_version_id=?", f.version());
            } catch (Exception error) {
                throw new IllegalStateException(error);
            }
        });
        assertThat(revalidate(f, 2).statusCode()).isEqualTo(412);
        assertThat(snapshot(f.version())).isEqualTo("NEEDS_REVALIDATION||3|1|2");
        assertThat(scalar("SELECT count(*) FROM document.revalidation_records WHERE document_version_id=?", f.version()))
                .isEqualTo(0L);
    }

    @Test
    void missingLinkInApprovalChainAndNewContentEachPreventPublish() throws Exception {
        for (boolean edit : List.of(true, false)) {
            var f = approved("TRACKED_BRANCH", "refs/heads/main", "src/Foo.java");
            stale(f, 1, SHA_B);
            assertThat(revalidate(f, 2).statusCode()).isEqualTo(200);
            if (edit) {
                execute("""
                        INSERT INTO document.content_revisions(tenant_id,document_version_id,revision_no,
                            content_ref,content_text,content_format,editor_identity_id)
                        VALUES (?,?,2,'draft/2','Changed','TEXT',?)
                        """, f.tenant(), f.version(), f.author());
            } else {
                execute("DELETE FROM document.revalidation_records WHERE document_version_id=?", f.version());
            }
            assertThat(publish(f, 3).statusCode()).isEqualTo(409);
            assertThat(outboxCount(f)).isZero();
        }
    }

    @Test
    void invalidEventRollsBackPublishAuditReceiptAndAggregateCounter() throws Exception {
        var f = approved("TRACKED_BRANCH", "refs/heads/main", "../invalid");
        assertThat(publish(f, 1).statusCode()).isEqualTo(422);
        assertThat(snapshot(f.version())).isEqualTo("APPROVED||1|1|1");
        assertThat(outboxCount(f)).isZero();
        assertThat(scalar("SELECT count(*) FROM document.publish_receipts WHERE document_version_id=?", f.version()))
                .isEqualTo(0L);
        assertThat(scalar("SELECT count(*) FROM document.publication_revisions WHERE document_id=?", f.document()))
                .isEqualTo(0L);
    }

    @Test
    void successiveVersionsWithIdenticalOptimisticRevisionsGetIncreasingPublicationRevisions() throws Exception {
        var first = approved("TRACKED_BRANCH", "refs/heads/main", "src/Foo.java");
        assertThat(publish(first, 1).statusCode()).isEqualTo(200);
        var second = new Fixture(first.tenant(), first.workspace(), first.repository(), first.collection(),
                first.document(), UUID.randomUUID(), UUID.randomUUID(), first.author(), first.staff(), first.manager());
        execute("""
                INSERT INTO document.document_versions(document_version_id,tenant_id,document_id,version_no,state,
                    review_stage,source_sha,source_target_kind,source_target_ref,source_config_revision,source_captured_at,
                    creator_actor_ref,initiated_by_identity_id)
                VALUES (?,?,?,2,'IN_REVIEW','MANAGER_APPROVAL',?,'TRACKED_BRANCH','refs/heads/main','cfg-1',now(),?,?)
                """, second.version(), second.tenant(), second.document(), SHA_A, second.author().toString(), second.author());
        execute("""
                INSERT INTO document.content_revisions(tenant_id,document_version_id,revision_no,content_ref,editor_identity_id)
                VALUES (?,?,1,'draft/1',?)
                """, second.tenant(), second.version(), second.author());
        ProvenanceTestFixtures.human(second.version(), second.author());
        execute("""
                INSERT INTO document.document_evidence_refs(document_evidence_id,tenant_id,document_version_id,evidence_type,source_ref)
                VALUES (?,?,?,'SOURCE','git://sha/2')
                """, second.evidence(), second.tenant(), second.version());
        approve(second);
        var response = publish(second, 1);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(payload(first).path("aggregateRevision").asLong()).isEqualTo(1L);
        assertThat(payload(second).path("aggregateRevision").asLong()).isEqualTo(2L);
        assertThat(payload(second).path("documentVersion").asInt()).isEqualTo(2);
    }

    @Test
    void brokerOutageCommitsPendingAndRecoversWithTheSameEventAndHeaders() throws Exception {
        relay.poll();
        var f = approved("TRACKED_BRANCH", "refs/heads/main", "src/Foo.java");
        var docker = KAFKA.getDockerClient();
        String eventId;
        docker.pauseContainerCmd(KAFKA.getContainerId()).exec();
        try {
            var response = publish(f, 1);
            assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
            eventId = payload(f).path("eventId").asString();
            assertThat(snapshot(f.version())).isEqualTo("PUBLISHED||2|1|2");
            relay.poll();
            assertThat(scalar("SELECT status || ':' || attempt_count FROM document.outbox_events WHERE document_version_id=?",
                    f.version())).isEqualTo("PENDING:1");
            assertThat(publish(f, 1).body()).isEqualTo(response.body());
            assertThat(outboxCount(f)).isOne();
        } finally {
            docker.unpauseContainerCmd(KAFKA.getContainerId()).exec();
        }
        Instant limit = Instant.now().plusSeconds(30);
        while (Instant.now().isBefore(limit)) {
            relay.poll();
            if ("PUBLISHED".equals(scalar("SELECT status FROM document.outbox_events WHERE document_version_id=?", f.version()))) break;
            Thread.sleep(200);
        }
        assertThat(scalar("""
                SELECT count(*) FROM document.outbox_events WHERE document_version_id=? AND status='PUBLISHED'
                  AND event_id::text=? AND kafka_partition IS NOT NULL AND kafka_offset IS NOT NULL AND attempt_count>=2
                """, f.version(), eventId)).isEqualTo(1L);
        var expected = payload(f);
        var scope = json.writeValueAsBytes(List.of(f.tenant(), f.workspace(), f.repository(), f.document()));
        String key = "v1:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(scope));
        try (var consumer = new KafkaConsumer<String, String>(Map.of("bootstrap.servers", KAFKA.getBootstrapServers(),
                "group.id", UUID.randomUUID().toString(), "auto.offset.reset", "earliest"),
                new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(TOPIC));
            limit = Instant.now().plusSeconds(20);
            while (Instant.now().isBefore(limit)) {
                for (var record : consumer.poll(Duration.ofMillis(500))) {
                    if (!key.equals(record.key())) continue;
                    assertThat(json.readTree(record.value())).isEqualTo(expected);
                    for (var name : List.of("eventId", "correlationId", "schemaVersion")) {
                        assertThat(record.headers().headers(name)).hasSize(1);
                        assertThat(new String(record.headers().lastHeader(name).value(), StandardCharsets.UTF_8))
                                .isEqualTo(expected.path(name).asString());
                    }
                    return;
                }
            }
            fail("No DocumentPublished received for the expected partition key");
        }
    }

    private void assertTenantIsolation(Fixture f) throws Exception {
        try (var connection = DriverManager.getConnection(databaseUrl(), "ld_s04_app", runtimePassword());
             var sql = connection.createStatement()) {
            connection.setAutoCommit(false);
            for (UUID tenant : List.of(UUID.randomUUID(), f.tenant())) {
                sql.execute("SET LOCAL app.tenant_id='" + tenant + "'");
                for (String table : List.of("outbox_events", "revalidation_records")) {
                    try (var rows = sql.executeQuery("SELECT 1 FROM document." + table + " WHERE document_version_id='" + f.version() + "'")) {
                        assertThat(rows.next()).isEqualTo(tenant.equals(f.tenant()));
                    }
                }
            }
            assertThatThrownBy(() -> sql.execute("UPDATE document.outbox_events SET status='DEAD'"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("permission denied");
            connection.rollback();
        }
        assertThat(scalar("""
                SELECT count(*) FROM pg_proc p JOIN pg_namespace n ON p.pronamespace=n.oid
                WHERE n.nspname='document' AND p.proname LIKE '%document_outbox_event%'
                  AND p.prosecdef AND pg_get_userbyid(p.proowner)='ld_s04_migrator'
                  AND has_function_privilege('ld_s04_app',p.oid,'EXECUTE')
                """)).isEqualTo(3L);
    }

    private Fixture approved(String kind, String ref, String path) throws Exception {
        var f = fixture("DRAFT", null, SHA_A);
        execute("""
                INSERT INTO document.source_links(source_link_id, tenant_id, document_id, document_version_id,
                    repository_connection_id, source_path, symbol, section_ref) VALUES (?,?,?,?,?,?,'Foo','intro')
                """, UUID.randomUUID(), f.tenant(), f.document(), f.version(), f.repository(), path);
        execute("""
                UPDATE document.document_versions SET state='IN_REVIEW',review_stage='MANAGER_APPROVAL',
                    source_target_kind=?,source_target_ref=? WHERE document_version_id=?
                """, kind, ref, f.version());
        approve(f);
        return f;
    }

    private void approve(Fixture f) throws Exception {
        current(f, SHA_A);
        var decision = json.writeValueAsString(Map.of("decision", "FINAL_APPROVE", "reason", "Verified source",
                "evidenceRefs", List.of(f.evidence())));
        var response = post(f, "manager-decisions", 0L, "approve", decision);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    }

    private void current(Fixture f, String head) {
        UPSTREAM.heads.put(f.repository(), head);
        source.overrides.put(f.version(), v -> {
            if (!v.sourceSha().equals(head)) throw new SourceChangedException(true);
            Instant now = Instant.now();
            String generation = head.equals(SHA_A) ? "1" : head.equals(SHA_B) ? "2" : "3";
            return new SourceReviewValidation(UUID.randomUUID().toString(), v.tenantId(), v.workspaceId(), v.id(),
                    v.revision(), v.repositoryConnectionId(), head, now, now.plusSeconds(25),
                    v.sourceTargetKind(), v.sourceTargetRef(), v.sourceConfigRevision(), generation);
        });
    }

    private void stale(Fixture f, long revision, String head) throws Exception {
        current(f, head);
        var response = publish(f, revision);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(409);
        assertThat(response.body()).contains("SOURCE_CHANGED_REVALIDATION_REQUIRED");
        assertThat(outboxCount(f)).isZero();
    }

    private long outboxCount(Fixture f) throws Exception {
        return (Long) scalar("SELECT count(*) FROM document.outbox_events WHERE document_version_id=?", f.version());
    }

    private tools.jackson.databind.JsonNode payload(Fixture f) throws Exception {
        return json.readTree((String) scalar("SELECT payload::text FROM document.outbox_events WHERE document_version_id=?", f.version()));
    }

    private HttpResponse<String> revalidate(Fixture f, long revision) throws Exception {
        return post(f, "revalidations", revision, null, "");
    }

    private HttpResponse<String> publish(Fixture f, long revision) throws Exception {
        return post(f, "publish", revision, "publish-" + revision, "{}");
    }

    private HttpResponse<String> post(Fixture f, String action, Long revision, String key, String body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                + "/api/v1/document-versions/" + f.version() + "/" + action))
                .header("Authorization", "Bearer " + token(f.manager())).header("Content-Type", "application/json")
                .header("X-Correlation-ID", "test-liv-131");
        if (revision != null) builder.header("If-Match", VersionEtags.format(f.version(), revision));
        if (key != null) builder.header("Idempotency-Key", key);
        return http.send(builder.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
