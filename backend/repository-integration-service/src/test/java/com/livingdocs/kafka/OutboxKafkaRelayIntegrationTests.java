package com.livingdocs.kafka;

import static org.junit.jupiter.api.Assertions.*;

import com.livingdocs.entity.GithubConnectionEntity;
import com.livingdocs.entity.RepositoryConnectionEntity;
import com.livingdocs.entity.TrackedBranchEntity;
import com.livingdocs.model.TargetKind;
import com.livingdocs.repository.OutboxRepository;
import com.livingdocs.repository.WebhookBindingDirectory;
import com.livingdocs.service.OutboxRelayService;
import com.livingdocs.service.WebhookAdmissionService;
import com.livingdocs.webhook.PreparedWebhook;
import com.livingdocs.webhook.RepositoryIdentity;
import com.livingdocs.webhook.WebhookClassifier;
import com.livingdocs.webhook.WebhookFoundation.Proposal;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
        "livingdocs.outbox.enabled=true",
        "livingdocs.outbox.poll-delay=600000ms",
        "livingdocs.outbox.send-timeout=3s",
        "livingdocs.outbox.base-retry-delay=50ms",
        "livingdocs.outbox.max-retry-delay=200ms",
        "livingdocs.outbox.max-attempts=3",
        "livingdocs.source.lookup.github-ready-statuses=CONNECTED",
        "livingdocs.source.http.allow-insecure-transport=true"
})
@ActiveProfiles("db")
class OutboxKafkaRelayIntegrationTests {
    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_kafka_relay_test")
                    .withUsername("postgres").withPassword("test-only");
    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.2");
    private static final AtomicInteger EXT_SEQ = new AtomicInteger(80000);
    private static final String SHA_A = "a".repeat(40);
    private static final String SHA_B = "b".repeat(40);

    static {
        KAFKA.start();
        if (DATABASE != null) {
            DATABASE.start();
            try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), "postgres", "test-only");
                 var statement = connection.createStatement()) {
                statement.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                statement.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                statement.execute("GRANT CONNECT ON DATABASE s02_kafka_relay_test TO ld_s02_migrator, ld_s02_app");
                statement.execute("CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator");
                statement.execute("GRANT USAGE ON SCHEMA repository TO ld_s02_app");
            } catch (SQLException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        if (DATABASE == null) {
            return;
        }
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "ld_s02_app");
        registry.add("spring.datasource.password", () -> "test-only");
        registry.add("spring.flyway.url", DATABASE::getJdbcUrl);
        registry.add("spring.flyway.user", () -> "ld_s02_migrator");
        registry.add("spring.flyway.password", () -> "test-only");
    }

    @PersistenceContext private EntityManager em;
    @Autowired private WebhookAdmissionService admission;
    @Autowired private OutboxRelayService relay;
    @Autowired private OutboxRepository outboxRepository;
    @Autowired private PlatformTransactionManager txManager;

    private final JsonMapper json = new JsonMapper();

    private UUID seedAndAdmitPush() {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID githubId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();
        String installRef = Integer.toString(EXT_SEQ.incrementAndGet());
        String externalRepoId = Integer.toString(EXT_SEQ.incrementAndGet());

        new TransactionTemplate(txManager).executeWithoutResult(tx -> {
            em.createNativeQuery("SELECT set_config('app.tenant_id', :tenant, true)")
                    .setParameter("tenant", tenant.toString()).getSingleResult();
            em.createNativeQuery("""
                    INSERT INTO repository.github_connections
                        (github_connection_id, tenant_id, external_installation_ref, credential_ref, status)
                    VALUES (:gh, :tenant, :install, 'fixture-pem', 'CONNECTED')
                    """).setParameter("gh", githubId).setParameter("tenant", tenant)
                    .setParameter("install", installRef).executeUpdate();

            em.createNativeQuery("""
                    INSERT INTO repository.repository_connections
                        (repository_connection_id, tenant_id, workspace_id, github_connection_id, external_repo_id, default_branch, status)
                    VALUES (:repo, :tenant, :ws, :gh, :extRepo, 'refs/heads/main', 'ACTIVE')
                    """).setParameter("repo", repoId).setParameter("tenant", tenant).setParameter("ws", workspace)
                    .setParameter("gh", githubId).setParameter("extRepo", externalRepoId).executeUpdate();

            em.createNativeQuery("""
                    INSERT INTO repository.tracked_branches
                        (tracked_branch_id, tenant_id, repository_connection_id, ref_name, active)
                    VALUES (:tb, :tenant, :repo, 'refs/heads/main', true)
                    """).setParameter("tb", UUID.randomUUID()).setParameter("tenant", tenant)
                    .setParameter("repo", repoId).executeUpdate();

            em.createNativeQuery("""
                    INSERT INTO repository.trigger_policy_revisions (tenant_id, scope_type, scope_ref, revision, rules)
                    VALUES (:tenant, 'REPOSITORY', :repo, 1, CAST('{"prVerification":"MANDATORY","commitAutomation":true,"mergeAutomation":true}' AS jsonb))
                    """).setParameter("tenant", tenant).setParameter("repo", repoId).executeUpdate();
            em.flush();
        });

        var meta = new TransactionTemplate(txManager).execute(tx -> {
            em.createNativeQuery("SELECT set_config('app.tenant_id', :tenant, true)")
                    .setParameter("tenant", tenant.toString()).getSingleResult();
            Object[] row = (Object[]) em.createNativeQuery("""
                    SELECT concat('v1:', r.config_revision, ':', g.config_revision), r.binding_revision
                    FROM repository.repository_connections r
                    JOIN repository.github_connections g ON g.tenant_id = r.tenant_id AND g.github_connection_id = r.github_connection_id
                    WHERE r.tenant_id = :tenant AND r.repository_connection_id = :repo
                    """).setParameter("tenant", tenant).setParameter("repo", repoId).getSingleResult();
            Number policyRev = (Number) em.createNativeQuery("""
                    SELECT MAX(authority_revision) FROM repository.trigger_policy_revisions
                    WHERE scope_type = 'PLATFORM' OR (tenant_id = :tenant AND scope_ref = :repo)
                    """).setParameter("tenant", tenant).setParameter("repo", repoId).getSingleResult();
            return new Object[]{row[0], ((Number) row[1]).longValue(), policyRev.longValue()};
        });

        var proposal = new Proposal(
                new WebhookBindingDirectory.Binding(tenant, workspace, repoId),
                TargetKind.BRANCH,
                "refs/heads/main",
                new WebhookClassifier.Intent("OFFICIAL_PROCESSING", "TRACKED_BRANCH", "PUSH_BEFORE_AFTER"),
                SHA_A,
                SHA_B,
                null,
                externalRepoId,
                false,
                false,
                (String) meta[0],
                (Long) meta[1],
                (Long) meta[2],
                0L,
                Instant.now().plusSeconds(10),
                githubId,
                new RepositoryIdentity(externalRepoId, "livingdocs-org", "livingdocs-core"),
                null);

        var res = admission.admit(
                new PreparedWebhook(List.of(proposal),
                        new com.livingdocs.model.SourceRequestDeadline(Duration.ofSeconds(8), System::nanoTime),
                        UUID.randomUUID().toString(), "push"),
                UUID.randomUUID());
        assertEquals(WebhookAdmissionService.Outcome.ACCEPTED, res.outcome());
        return tenant;
    }

    @Test
    void relaysC1EventToRealKafkaTopicAndMarksOutboxPublished() throws Exception {
        UUID tenant = seedAndAdmitPush();

        var report = relay.drainOnce();
        assertTrue(report.publishedCount() >= 1);

        try (var admin = AdminClient.create(Map.of(
                AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            var topicDesc = admin.describeTopics(List.of("livingdocs.repository.events.v1"))
                    .topicNameValues().get("livingdocs.repository.events.v1").get();
            assertEquals(3, topicDesc.partitions().size(), "Q2 requires 3 partitions on livingdocs.repository.events.v1");
        }

        Object[] outboxRow = new TransactionTemplate(txManager).execute(tx -> {
            em.createNativeQuery("SELECT set_config('app.tenant_id', :tenant, true)")
                    .setParameter("tenant", tenant.toString()).getSingleResult();
            return (Object[]) em.createNativeQuery("""
                    SELECT event_id, correlation_id, partition_key, status, kafka_partition, kafka_offset
                    FROM repository.repository_event_outbox WHERE tenant_id = :t
                    """).setParameter("t", tenant).getSingleResult();
        });

        String eventId = outboxRow[0].toString();
        String correlationId = outboxRow[1].toString();
        String partitionKey = (String) outboxRow[2];
        assertEquals("PUBLISHED", outboxRow[3]);
        assertNotNull(outboxRow[4]);
        assertNotNull(outboxRow[5]);

        try (var consumer = new KafkaConsumer<String, String>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-s02-relay-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName(),
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName()))) {
            consumer.subscribe(List.of("livingdocs.repository.events.v1"));
            ConsumerRecord<String, String> matched = null;
            Instant stop = Instant.now().plusSeconds(10);
            while (matched == null && Instant.now().isBefore(stop)) {
                for (var rec : consumer.poll(Duration.ofMillis(300))) {
                    if (partitionKey.equals(rec.key())) {
                        JsonNode body = json.readTree(rec.value());
                        if (eventId.equals(body.get("eventId").asString())) {
                            matched = rec;
                            break;
                        }
                    }
                }
            }
            assertNotNull(matched, "Expected published C1 event on Kafka topic");
            assertEquals(eventId, new String(matched.headers().lastHeader("eventId").value(), StandardCharsets.UTF_8));
            assertEquals(correlationId, new String(matched.headers().lastHeader("correlationId").value(), StandardCharsets.UTF_8));
            assertEquals("1", new String(matched.headers().lastHeader("schemaVersion").value(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void retainsRetriableOutboxRowOnBrokerOutageAndRepublishesSameEventIdOnRecovery() throws Exception {
        UUID tenant = seedAndAdmitPush();

        // Simulate real Kafka broker outage through OutboxRelayServiceImpl + KafkaOutboxPublisher pointed at closed port
        var outageProps = new com.livingdocs.config.OutboxRelayProperties(
                true, "livingdocs.repository.events.v1", 3, (short) 1, false,
                25, Duration.ofSeconds(60), Duration.ofSeconds(30), Duration.ofSeconds(1),
                Duration.ofMillis(30), Duration.ofMillis(200), 3, "outage-worker");
        var outageFactory = new org.springframework.kafka.core.DefaultKafkaProducerFactory<String, String>(Map.of(
                org.apache.kafka.clients.producer.ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, "127.0.0.1:19999",
                org.apache.kafka.clients.producer.ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG,
                        org.apache.kafka.common.serialization.StringSerializer.class,
                org.apache.kafka.clients.producer.ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG,
                        org.apache.kafka.common.serialization.StringSerializer.class,
                org.apache.kafka.clients.producer.ProducerConfig.MAX_BLOCK_MS_CONFIG, 1000,
                org.apache.kafka.clients.producer.ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 1000,
                org.apache.kafka.clients.producer.ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 1200));
        var outagePublisher = new KafkaOutboxPublisher(
                new org.springframework.kafka.core.KafkaTemplate<>(outageFactory), outageProps);
        var outageRelay = new com.livingdocs.service.impl.OutboxRelayServiceImpl(
                outboxRepository, outagePublisher, outageProps);

        Object[] originalRow = new TransactionTemplate(txManager).execute(tx -> {
            em.createNativeQuery("SELECT set_config('app.tenant_id', :tenant, true)")
                    .setParameter("tenant", tenant.toString()).getSingleResult();
            return (Object[]) em.createNativeQuery(
                    "SELECT event_id, partition_key, payload::text FROM repository.repository_event_outbox WHERE tenant_id = :t")
                    .setParameter("t", tenant).getSingleResult();
        });
        String originalEventId = originalRow[0].toString();
        String originalPartitionKey = (String) originalRow[1];
        String originalPayloadJson = (String) originalRow[2];

        try {
            var outageReport = outageRelay.drainOnce();
            assertTrue(outageReport.retriedCount() >= 1);
        } finally {
            outageFactory.destroy();
        }

        Object[] pendingRow = new TransactionTemplate(txManager).execute(tx -> {
            em.createNativeQuery("SELECT set_config('app.tenant_id', :tenant, true)")
                    .setParameter("tenant", tenant.toString()).getSingleResult();
            return (Object[]) em.createNativeQuery("""
                    SELECT event_id, status, attempt_count, last_error_code
                    FROM repository.repository_event_outbox WHERE tenant_id = :t
                    """).setParameter("t", tenant).getSingleResult();
        });
        assertEquals(originalEventId, pendingRow[0].toString());
        assertEquals("PENDING", pendingRow[1]);
        assertEquals(1, ((Number) pendingRow[2]).intValue());
        assertNotNull(pendingRow[3]);

        // Wait briefly for next_attempt_at to become due, then drainOnce() against real Kafka
        Thread.sleep(60);
        var report = relay.drainOnce();
        assertTrue(report.publishedCount() >= 1);

        try (var admin = AdminClient.create(Map.of(
                AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            var topicDesc = admin.describeTopics(List.of("livingdocs.repository.events.v1"))
                    .topicNameValues().get("livingdocs.repository.events.v1").get();
            assertEquals(3, topicDesc.partitions().size(), "Q2 requires 3 partitions on livingdocs.repository.events.v1");
        }

        Object[] publishedRow = new TransactionTemplate(txManager).execute(tx -> {
            em.createNativeQuery("SELECT set_config('app.tenant_id', :tenant, true)")
                    .setParameter("tenant", tenant.toString()).getSingleResult();
            return (Object[]) em.createNativeQuery("""
                    SELECT event_id, status, attempt_count FROM repository.repository_event_outbox WHERE tenant_id = :t
                    """).setParameter("t", tenant).getSingleResult();
        });
        assertEquals(originalEventId, publishedRow[0].toString());
        assertEquals("PUBLISHED", publishedRow[1]);
        assertEquals(2, ((Number) publishedRow[2]).intValue());

        // Consume recovered message from Kafka and verify exact immutable payload & eventId
        try (var consumer = new KafkaConsumer<String, String>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-s02-recovery-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName(),
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName()))) {
            consumer.subscribe(List.of("livingdocs.repository.events.v1"));
            ConsumerRecord<String, String> recovered = null;
            Instant stop = Instant.now().plusSeconds(10);
            while (recovered == null && Instant.now().isBefore(stop)) {
                for (var rec : consumer.poll(Duration.ofMillis(300))) {
                    if (originalPartitionKey.equals(rec.key())
                            && originalEventId.equals(json.readTree(rec.value()).get("eventId").asString())) {
                        recovered = rec;
                        break;
                    }
                }
            }
            assertNotNull(recovered, "Expected recovered C1 event on Kafka topic");
            assertEquals(json.readTree(originalPayloadJson), json.readTree(recovered.value()));
        }

        // Exhaustion through OutboxRelayServiceImpl.drainOnce() transitions to DEAD with dead_lettered_at
        UUID deadTenant = seedAndAdmitPush();
        var deadOutageFactory = new org.springframework.kafka.core.DefaultKafkaProducerFactory<String, String>(Map.of(
                org.apache.kafka.clients.producer.ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, "127.0.0.1:19999",
                org.apache.kafka.clients.producer.ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG,
                        org.apache.kafka.common.serialization.StringSerializer.class,
                org.apache.kafka.clients.producer.ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG,
                        org.apache.kafka.common.serialization.StringSerializer.class,
                org.apache.kafka.clients.producer.ProducerConfig.MAX_BLOCK_MS_CONFIG, 500,
                org.apache.kafka.clients.producer.ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 500,
                org.apache.kafka.clients.producer.ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 700));
        var deadRelayProps = new com.livingdocs.config.OutboxRelayProperties(
                true, "livingdocs.repository.events.v1", 3, (short) 1, false,
                25, Duration.ofSeconds(60), Duration.ofSeconds(30), Duration.ofSeconds(1),
                Duration.ofMillis(10), Duration.ofMillis(10), 3, "dead-relay-worker");
        var deadRelay = new com.livingdocs.service.impl.OutboxRelayServiceImpl(
                outboxRepository,
                new KafkaOutboxPublisher(new org.springframework.kafka.core.KafkaTemplate<>(deadOutageFactory), deadRelayProps),
                deadRelayProps);
        try {
            for (int attempt = 1; attempt <= 3; attempt++) {
                var r = deadRelay.drainOnce();
                if (attempt < 3) {
                    assertTrue(r.retriedCount() >= 1);
                    Thread.sleep(25);
                } else {
                    assertTrue(r.deadLetteredCount() >= 1);
                }
            }
        } finally {
            deadOutageFactory.destroy();
        }
        Object[] deadRow = new TransactionTemplate(txManager).execute(tx -> {
            em.createNativeQuery("SELECT set_config('app.tenant_id', :tenant, true)")
                    .setParameter("tenant", deadTenant.toString()).getSingleResult();
            return (Object[]) em.createNativeQuery("""
                    SELECT status, attempt_count, dead_lettered_at
                    FROM repository.repository_event_outbox WHERE tenant_id = :t
                    """).setParameter("t", deadTenant).getSingleResult();
        });
        assertEquals("DEAD", deadRow[0]);
        assertEquals(3, ((Number) deadRow[1]).intValue());
        assertNotNull(deadRow[2]);
        assertTrue(outboxRepository.claim("dead-worker", 10, 30).stream()
                .noneMatch(r -> r.tenantId().equals(deadTenant)));
    }
}
