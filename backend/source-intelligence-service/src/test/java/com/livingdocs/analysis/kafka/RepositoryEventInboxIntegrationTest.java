package com.livingdocs.analysis.kafka;

import com.livingdocs.analysis.impact.ImpactClassifier.TargetKind;
import com.livingdocs.analysis.model.ControlledDraftWorkflow;
import com.livingdocs.analysis.model.RepositoryEventAuthority;
import com.livingdocs.analysis.repository.ControlledDraftWorkRepository;
import tools.jackson.databind.json.JsonMapper;
import static com.livingdocs.analysis.kafka.C1RepositoryEventDecoder.GROUP;
import static com.livingdocs.analysis.kafka.C1RepositoryEventDecoder.TOPIC;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.livingdocs.analysis.kafka.C1RepositoryEventDecoder.Rejected;
import com.livingdocs.analysis.port.ScopeAuthorizationPort.WorkerScopeRequest;
import com.livingdocs.analysis.repository.AnalysisWorkerStore;
import com.livingdocs.analysis.repository.RepositoryEventInboxStore;
import com.livingdocs.analysis.security.S03TenantContext;
import com.livingdocs.analysis.service.impl.RepositoryEventAdmissionServiceImpl;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
class RepositoryEventInboxIntegrationTest {
    @Container static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.2");
    @Container static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String BEFORE = "a".repeat(40);
    private static final String AFTER = "b".repeat(40);
    private static JdbcTemplate app;
    private static JdbcTemplate migrator;
    private static S03TenantContext tenants;
    private static TransactionTemplate transactions;
    private static RepositoryEventAdmissionServiceImpl admission;
    private static AnalysisWorkerStore worker;
    private final C1RepositoryEventDecoder decoder = new C1RepositoryEventDecoder();

    @BeforeAll
    static void prepare() throws Exception {
        var admin = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(), POSTGRES.getPassword()));
        admin.execute("CREATE ROLE ld_s03_app LOGIN NOSUPERUSER NOBYPASSRLS PASSWORD 'test_app'");
        admin.execute("CREATE ROLE ld_s03_migrator LOGIN NOSUPERUSER NOBYPASSRLS PASSWORD 'test_migrator'");
        admin.execute("CREATE SCHEMA intelligence AUTHORIZATION ld_s03_migrator");
        var migration = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "ld_s03_migrator", "test_migrator")
                .schemas("intelligence").defaultSchema("intelligence").target("2").load();
        assertThat(migration.migrate().migrationsExecuted).isEqualTo(2);
        var current = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "ld_s03_migrator", "test_migrator")
                .schemas("intelligence").defaultSchema("intelligence").load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(3);
        current.validate();
        assertThat(admin.queryForObject("""
                SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
                WHERE n.nspname='intelligence' AND c.relrowsecurity AND c.relkind='r'
                """, Long.class)).isEqualTo(10);
        var ds = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "ld_s03_app", "test_app");
        app = new JdbcTemplate(ds);
        migrator = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "ld_s03_migrator", "test_migrator"));
        var tx = new DataSourceTransactionManager(ds);
        tenants = new S03TenantContext(app, tx);
        transactions = new TransactionTemplate(tx);
        admission = new RepositoryEventAdmissionServiceImpl(new RepositoryEventInboxStore(app), tenants);
        worker = new AnalysisWorkerStore(app, tenants);
        try (var kafka = AdminClient.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            kafka.createTopics(List.of(new NewTopic(TOPIC, 3, (short) 1))).all().get(15, TimeUnit.SECONDS);
        }
    }

    @Test
    void controlledDraftLeaseRecoveryPreservesExecutionAndFencesOldClaim() throws Exception {
        UUID tenant = UUID.randomUUID();
        var event = event(tenant, BEFORE, AFTER, 1);
        var admitted = admission.admit(decode(event)).jobId();
        var wire = event.path("scope");
        var scope = new ControlledDraftWorkflow.Scope(tenant, UUID.fromString(wire.path("workspaceId").asText()),
                UUID.fromString(wire.path("repositoryConnectionId").asText()));
        var repo = new ControlledDraftWorkRepository(app, tenants, new JsonMapper(), true, 300);
        var source = new ControlledDraftWorkflow.Source(TargetKind.TRACKED_BRANCH, "refs/heads/main",
                AFTER, BEFORE, "v1:1:1", new RepositoryEventAuthority(1, 1, 1, "1", "1", null, null, null));
        var fact = new ControlledDraftWorkflow.Fact("evidence", "Probe.java", "Probe.route", "API_ROUTE",
                new ControlledDraftWorkflow.SourceSide(BEFORE, "/old", 3, 3),
                new ControlledDraftWorkflow.SourceSide(AFTER, "/new", 3, 3));
        var binding = UUID.randomUUID();
        var candidate = new ControlledDraftWorkflow.Candidate("candidate", UUID.randomUUID(), UUID.randomUUID(),
                BEFORE, binding, "link:" + binding, "GET", fact);
        tenants.writeInTenant(tenant, () -> {
            var seed = new ControlledDraftWorkflow.Seed(source, List.of(candidate), null);
            repo.enqueue(scope, admitted, "attempt", seed);
            repo.enqueue(scope, admitted, "attempt", seed);
            return null;
        });
        assertThat(app.queryForObject("SELECT count(*) FROM intelligence.controlled_draft_work", Long.class)).isZero();
        var wrongScope = new ControlledDraftWorkflow.Scope(tenant, scope.workspaceId(), UUID.randomUUID());
        assertThat(tenants.readInTenant(tenant, () -> repo.readback(wrongScope, admitted))).isNull();
        var claim = repo.claim().orElseThrow();
        var before = repo.load(claim).orElseThrow();
        assertThat(repo.claim()).isEmpty();
        var payload = new JsonMapper().createObjectNode().put("executionId", before.executionId().toString());
        repo.checkpointExecution(before, payload);
        var next = repo.claim().orElseThrow();
        var after = repo.load(next).orElseThrow();
        assertThat(after.executionId()).isEqualTo(before.executionId());
        assertThat(after.operationId()).isEqualTo(before.operationId());
        assertThat(after.execution()).isEqualTo(payload);
        assertThat(repo.load(claim)).isEmpty();
        repo.finish(before, ControlledDraftWorkflow.State.STALE, "OLD_LEASE", null, null, null);
        assertThat(repo.load(next)).isPresent();
        repo.finish(after, ControlledDraftWorkflow.State.STALE, "TEST_TERMINAL", null, null, null);
        assertThat(repo.claim()).isEmpty();
    }

    @Test
    void commitBeforeOffsetAndRecoverAfterRestartIncludingPoison() throws Exception {
        UUID tenant = UUID.randomUUID();
        var body = event(tenant, BEFORE, AFTER, 1);
        var good = record(body);
        var poison = record(body);
        poison.headers().remove("schemaVersion");
        try (var producer = new KafkaProducer<byte[], byte[]>(Map.of("bootstrap.servers", KAFKA.getBootstrapServers(),
                "acks", "all"), new ByteArraySerializer(), new ByteArraySerializer())) {
            producer.send(good).get(10, TimeUnit.SECONDS);
            producer.send(poison).get(10, TimeUnit.SECONDS);
        }
        try (var consumer = consumer();
             var lock = java.sql.DriverManager.getConnection(
                     POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            lock.setAutoCommit(false);
            try (var statement = lock.createStatement()) {
                statement.execute("LOCK TABLE intelligence.analysis_jobs IN ACCESS EXCLUSIVE MODE");
            }
            var blocked = next(consumer);
            var listener = new RepositorySourceEventListener(decoder, admission, new SimpleMeterRegistry());
            try {
                assertThatThrownBy(() -> listener.consume(blocked, () -> {
                    throw new AssertionError("acknowledged before durable admission");
                })).isInstanceOf(DataAccessException.class);
                assertThat(consumer.committed(Set.of(new TopicPartition(TOPIC, 0))).values())
                        .allMatch(mark -> mark == null || mark.offset() <= blocked.offset());
            } finally {
                lock.rollback();
            }
            assertThat(count("analysis_jobs", tenant)).isZero();
            assertThat(count("repository_event_inbox", tenant)).isZero();
        }
        var meters = new SimpleMeterRegistry();
        var listener = new RepositorySourceEventListener(decoder, admission, meters);
        try (var consumer = consumer()) {
            var polled = next(consumer);
            long offset = polled.offset();
            assertThatThrownBy(() -> listener.consume(polled, () -> {
                assertThat(count("analysis_jobs", tenant)).isEqualTo(1);
                assertThat(count("repository_event_inbox", tenant)).isEqualTo(1);
                throw new IllegalStateException("test crash after DB commit");
            })).isInstanceOf(IllegalStateException.class);
            assertThat(consumer.committed(Set.of(new TopicPartition(TOPIC, 0))).values())
                    .allMatch(mark -> mark == null || mark.offset() <= offset);
        }
        try (var restarted = consumer()) {
            var replay = next(restarted);
            listener.consume(replay, restarted::commitSync);
            assertThat(count("analysis_jobs", tenant)).isEqualTo(1);
            assertThat(meters.counter("livingdocs.s03.inbox.records", "disposition", "duplicate").count())
                    .isEqualTo(1);
            var invalid = next(restarted);
            listener.consume(invalid, () -> {
                assertThat(migrator.queryForObject("""
                        SELECT error_code FROM intelligence.repository_event_quarantine
                        WHERE topic = ? AND partition_number = ? AND record_offset = ?
                        """, String.class, TOPIC, invalid.partition(), invalid.offset())).isEqualTo("C1_HEADERS");
                restarted.commitSync();
            });
            assertThat(restarted.committed(Set.of(new TopicPartition(TOPIC, 0)))
                    .get(new TopicPartition(TOPIC, 0)).offset()).isEqualTo(invalid.offset() + 1);
        }
    }

    @Test
    void admissionRollsBackAndReconcilesBothIdentitiesAcrossOccurrences() throws Exception {
        UUID tenant = UUID.randomUUID();
        var first = event(tenant, BEFORE, AFTER, 1);
        var decoded = decode(first);
        transactions.executeWithoutResult(tx -> {
            admission.admit(decoded);
            tx.setRollbackOnly();
        });
        assertThat(count("analysis_jobs", tenant)).isZero();
        assertThat(count("repository_event_inbox", tenant)).isZero();

        var admitted = admission.admit(decoded);
        assertThat(admitted.duplicate()).isFalse();
        UUID initial = admitted.jobId();
        assertThat(admission.admit(decoded)).isEqualTo(
                new com.livingdocs.analysis.service.RepositoryEventAdmissionService.Admission(initial, true));
        var alias = first.deepCopy().put("eventId", UUID.randomUUID().toString());
        assertThat(admission.admit(decode(alias))).isEqualTo(
                new com.livingdocs.analysis.service.RepositoryEventAdmissionService.Admission(initial, true));

        var changed = first.deepCopy();
        ((ObjectNode) changed.get("scope")).put("policyRevision", 2);
        assertThatThrownBy(() -> admission.admit(decode(changed))).isInstanceOf(Rejected.class)
                .hasMessage("EVENT_ID_CONFLICT");
        changed.put("eventId", UUID.randomUUID().toString());
        assertThatThrownBy(() -> admission.admit(decode(changed))).isInstanceOf(Rejected.class)
                .hasMessage("OCCURRENCE_CONFLICT");
        var foreign = first.deepCopy();
        UUID other = UUID.randomUUID();
        ((ObjectNode) foreign.get("scope")).put("tenantId", other.toString());
        assertThatThrownBy(() -> admission.admit(decode(foreign))).isInstanceOf(Rejected.class)
                .hasMessage("EVENT_ID_CONFLICT");
        assertThat(count("analysis_jobs", other)).isZero();

        var reverse = first.deepCopy().put("eventId", UUID.randomUUID().toString());
        ((ObjectNode) reverse.get("source")).put("targetGeneration", 2);
        ((ObjectNode) reverse.get("source").get("comparison")).put("baseSha", AFTER).put("headSha", BEFORE);
        var again = first.deepCopy().put("eventId", UUID.randomUUID().toString());
        ((ObjectNode) again.get("source")).put("targetGeneration", 3);
        assertThat(Set.of(initial, admission.admit(decode(reverse)).jobId(), admission.admit(decode(again)).jobId())).hasSize(3);
        assertThat(count("analysis_jobs", tenant)).isEqualTo(3);
        assertThat(count("repository_event_inbox", tenant)).isEqualTo(4);
    }

    @Test
    void runtimeRoleCannotReadOtherTenantsOrForgeWorkerLeases() throws Exception {
        UUID tenant = UUID.randomUUID();
        admission.admit(decode(event(tenant, BEFORE, AFTER, 1)));
        assertThat(app.queryForObject("select count(*) from intelligence.analysis_jobs", Long.class)).isZero();
        assertThatThrownBy(() -> app.queryForObject("select count(*) from intelligence.repository_event_quarantine",
                Long.class)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> tenants.writeInTenant(tenant, () -> app.update("""
                update intelligence.analysis_jobs set status='CLAIMED', current_attempt_id='fake',
                lease_expires_at=clock_timestamp() + interval '1 minute' where tenant_id=?
                """, tenant))).isInstanceOf(DataAccessException.class);

        // Claims may select a different tenant in the same isolated database. Every claim must be exclusive.
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var left = pool.submit(() -> worker.claim(1, 2));
            var right = pool.submit(() -> worker.claim(1, 2));
            var first = left.get();
            var second = right.get();
            var a = first.or(() -> second).orElseThrow();
            if (first.isPresent() && second.isPresent()) {
                assertThat(first.get().jobId()).isNotEqualTo(second.get().jobId());
            }
            var request = new WorkerScopeRequest("workload:s03", a.tenantId(), a.workspaceId(), a.repositoryId(),
                    a.externalKey(), a.attemptId(), Set.of("s03:analysis:execute"), a.jobId());
            assertThat(worker.active(request)).isTrue();
            Thread.sleep(1100);
            assertThat(worker.active(request)).isFalse();
            worker.finish(a, AnalysisWorkerStore.Disposition.FAILED, "EXPIRED_ATTEMPT", 0);
            assertThat(tenants.readInTenant(a.tenantId(), () -> app.queryForObject("""
                    select status from intelligence.analysis_jobs where job_id=?
                    """, String.class, a.jobId()))).isEqualTo("CLAIMED");
        }
    }

    @Test
    void malformedSchemaAndKeyAreRejected() throws Exception {
        var body = event(UUID.randomUUID(), BEFORE, AFTER, 1);
        var wire = record(body);
        var wrongKey = new ConsumerRecord<byte[], byte[]>(TOPIC, 0, 0, new byte[] {1}, wire.value());
        assertThatThrownBy(() -> decoder.decode(wrongKey)).hasMessage("C1_KEY");
        body.put("token", "rejected-field");
        assertThatThrownBy(() -> decode(body)).hasMessage("C1_SCHEMA");
    }

    private static long count(String table, UUID tenant) {
        return tenants.readInTenant(tenant, () -> app.queryForObject(
                "select count(*) from intelligence." + table + " where tenant_id=?", Long.class, tenant));
    }

    private C1RepositoryEventDecoder.Event decode(ObjectNode body) throws Exception {
        var record = record(body);
        var consumerRecord = new ConsumerRecord<>(TOPIC, 0, 0, record.key(), record.value());
        record.headers().forEach(consumerRecord.headers()::add);
        return decoder.decode(consumerRecord);
    }

    private static ProducerRecord<byte[], byte[]> record(ObjectNode body) throws Exception {
        var scope = body.get("scope");
        var source = body.get("source");
        var key = "v1:" + C1RepositoryEventDecoder.sha256(JSON.writeValueAsBytes(List.of(scope.get("tenantId").asText(),
                scope.get("workspaceId").asText(), scope.get("repositoryConnectionId").asText(),
                source.get("targetKind").asText(), source.get("targetRef").asText())));
        var record = new ProducerRecord<>(TOPIC, 0, key.getBytes(StandardCharsets.UTF_8), JSON.writeValueAsBytes(body));
        record.headers().add("eventId", body.get("eventId").asText().getBytes(StandardCharsets.UTF_8));
        record.headers().add("correlationId", body.get("correlationId").asText().getBytes(StandardCharsets.UTF_8));
        record.headers().add("schemaVersion", "1".getBytes(StandardCharsets.UTF_8));
        return record;
    }

    private static ObjectNode event(UUID tenant, String base, String head, int generation) throws Exception {
        var node = (ObjectNode) JSON.readTree("""
                {"eventType":"RepositorySourceChanged","schemaVersion":1,"occurredAt":"2026-12-12T00:00:00Z",
                "origin":{"producer":"S02","provider":"GITHUB","deliveryId":"test-delivery"},
                "scope":{"bindingRevision":1,"policyRevision":1,
                         "repository":{"providerRepositoryId":"1","owner":"example","name":"fixture"}},
                "source":{"processingMode":"OFFICIAL_PROCESSING","targetKind":"TRACKED_BRANCH",
                          "targetRef":"refs/heads/main","isForcePush":false,"comparison":{"kind":"PUSH_BEFORE_AFTER"}}}
                """);
        node.put("eventId", UUID.randomUUID().toString()).put("correlationId", UUID.randomUUID().toString());
        ((ObjectNode) node.get("scope")).put("tenantId", tenant.toString())
                .put("workspaceId", UUID.randomUUID().toString()).put("repositoryConnectionId", UUID.randomUUID().toString());
        ((ObjectNode) node.get("source")).put("targetGeneration", generation);
        ((ObjectNode) node.get("source").get("comparison")).put("baseSha", base).put("headSha", head);
        return node;
    }

    private static KafkaConsumer<byte[], byte[]> consumer() {
        var consumer = new KafkaConsumer<byte[], byte[]>(Map.of("bootstrap.servers", KAFKA.getBootstrapServers(),
                "group.id", GROUP, "enable.auto.commit", false, "auto.offset.reset", "earliest", "max.poll.records", 1),
                new ByteArrayDeserializer(), new ByteArrayDeserializer());
        consumer.subscribe(List.of(TOPIC));
        return consumer;
    }

    private static ConsumerRecord<byte[], byte[]> next(KafkaConsumer<byte[], byte[]> consumer) {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (System.nanoTime() < deadline) {
            var batch = consumer.poll(Duration.ofMillis(250));
            if (!batch.isEmpty()) return batch.iterator().next();
        }
        throw new AssertionError("Expected Kafka record");
    }
}
