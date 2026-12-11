package com.livingdocs.repository;

import static org.junit.jupiter.api.Assertions.*;

import com.livingdocs.entity.GithubConnectionEntity;
import com.livingdocs.entity.RepositoryConnectionEntity;
import com.livingdocs.entity.SourceTargetKey;
import com.livingdocs.entity.TrackedBranchEntity;
import com.livingdocs.model.SourceScope;
import com.livingdocs.model.TargetKind;
import com.livingdocs.service.WebhookAdmissionService;
import com.livingdocs.service.WebhookAdmissionService.Outcome;
import com.livingdocs.webhook.PreparedWebhook;
import com.livingdocs.webhook.RepositoryIdentity;
import com.livingdocs.webhook.WebhookClassifier;
import com.livingdocs.webhook.WebhookFoundation.Proposal;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = {
        "livingdocs.source.lookup.github-ready-statuses=CONNECTED",
        "livingdocs.source.http.allow-insecure-transport=true"
})
@ActiveProfiles("db")
class WebhookAdmissionPersistenceTests {
    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_webhook_admission_test")
                    .withUsername("postgres").withPassword("test-only");
    private static final AtomicInteger EXTERNAL_SEQ = new AtomicInteger(90000);
    private static final String SHA_A = "a".repeat(40);
    private static final String SHA_B = "b".repeat(40);
    private static final String SHA_C = "c".repeat(40);

    static {
        if (DATABASE != null) {
            DATABASE.start();
            try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), "postgres", "test-only");
                 var statement = connection.createStatement()) {
                statement.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                statement.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                statement.execute("GRANT CONNECT ON DATABASE s02_webhook_admission_test TO ld_s02_migrator, ld_s02_app");
                statement.execute("CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator");
                statement.execute("GRANT USAGE ON SCHEMA repository TO ld_s02_app");
            } catch (SQLException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry properties) {
        if (DATABASE == null) {
            return;
        }
        properties.add("spring.datasource.url", DATABASE::getJdbcUrl);
        properties.add("spring.datasource.username", () -> "ld_s02_app");
        properties.add("spring.datasource.password", () -> "test-only");
        properties.add("spring.flyway.url", DATABASE::getJdbcUrl);
        properties.add("spring.flyway.user", () -> "ld_s02_migrator");
        properties.add("spring.flyway.password", () -> "test-only");
    }

    @PersistenceContext private EntityManager em;
    @Autowired private WebhookAdmissionService admission;
    @Autowired private OutboxRepository outboxRepository;
    @Autowired private PlatformTransactionManager txManager;
    @Autowired private org.flywaydb.core.Flyway flyway;

    private record Fixture(UUID tenant, UUID workspace, UUID githubId, UUID repoId, String externalRepoId, String configRev,
                           long bindingRev, long policyRev) {}

    private Fixture createFixture() {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID githubId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();
        String installRef = Integer.toString(EXTERNAL_SEQ.incrementAndGet());
        String externalRepoId = Integer.toString(EXTERNAL_SEQ.incrementAndGet());

        new TransactionTemplate(txManager).executeWithoutResult(tx -> {
            bindTenant(tenant);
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

        return new TransactionTemplate(txManager).execute(tx -> {
            bindTenant(tenant);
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
            return new Fixture(tenant, workspace, githubId, repoId, externalRepoId,
                    (String) row[0], ((Number) row[1]).longValue(), policyRev.longValue());
        });
    }

    private void bindTenant(UUID tenant) {
        em.createNativeQuery("SELECT set_config('app.tenant_id', :tenant, true)")
                .setParameter("tenant", tenant.toString()).getSingleResult();
    }

    private Proposal pushProposal(Fixture f, String baseSha, String headSha, long expectedVersion, long policyRev) {
        return new Proposal(
                new WebhookBindingDirectory.Binding(f.tenant(), f.workspace(), f.repoId()),
                TargetKind.BRANCH,
                "refs/heads/main",
                new WebhookClassifier.Intent("OFFICIAL_PROCESSING", "TRACKED_BRANCH", "PUSH_BEFORE_AFTER"),
                baseSha,
                headSha,
                null,
                f.externalRepoId(),
                false,
                false,
                f.configRev(),
                f.bindingRev(),
                policyRev,
                expectedVersion,
                Instant.now().plusSeconds(10),
                f.githubId(),
                new RepositoryIdentity(f.externalRepoId(), "livingdocs-org", "livingdocs-core"),
                null);
    }

    @Test
    void verifiesFlywayAndRlsCountsMatchCiExpectations() {
        long migrations = java.util.Arrays.stream(flyway.info().applied())
                .filter(m -> m.getState().isApplied())
                .count();
        Number rlsTables = (Number) em.createNativeQuery(
                "SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace "
                        + "WHERE n.nspname = 'repository' AND c.relkind = 'r' AND c.relrowsecurity").getSingleResult();
        assertEquals(12L, migrations);
        assertEquals(15L, rlsTables.longValue());
    }

    @Test
    void admitsPushAtomicallyDeduplicatesDeliveryAndSeparatesAbaOccurrences() {
        Fixture f = createFixture();
        String delivery1 = UUID.randomUUID().toString();

        var first = admission.admit(
                new PreparedWebhook(List.of(pushProposal(f, SHA_A, SHA_B, 0L, f.policyRev())),
                        new com.livingdocs.model.SourceRequestDeadline(java.time.Duration.ofSeconds(8), System::nanoTime),
                        delivery1, "push"),
                UUID.randomUUID());
        assertEquals(WebhookAdmissionService.Outcome.ACCEPTED, first.outcome());
        assertEquals(1, first.acceptedCount());

        // Duplicate deliveryId must be idempotent and not bump generation or add outbox row
        var duplicate = admission.admit(
                new PreparedWebhook(List.of(pushProposal(f, SHA_A, SHA_B, 0L, f.policyRev())),
                        new com.livingdocs.model.SourceRequestDeadline(java.time.Duration.ofSeconds(8), System::nanoTime),
                        delivery1, "push"),
                UUID.randomUUID());
        assertEquals(WebhookAdmissionService.Outcome.DUPLICATE, duplicate.outcome());
        assertEquals(0, duplicate.acceptedCount());

        // B -> A and A -> B recurring transitions create distinct generations & outbox rows
        var second = admission.admit(
                new PreparedWebhook(List.of(pushProposal(f, SHA_B, SHA_A, 1L, f.policyRev())),
                        new com.livingdocs.model.SourceRequestDeadline(java.time.Duration.ofSeconds(8), System::nanoTime),
                        UUID.randomUUID().toString(), "push"),
                UUID.randomUUID());
        assertEquals(WebhookAdmissionService.Outcome.ACCEPTED, second.outcome());

        var third = admission.admit(
                new PreparedWebhook(List.of(pushProposal(f, SHA_A, SHA_B, 2L, f.policyRev())),
                        new com.livingdocs.model.SourceRequestDeadline(java.time.Duration.ofSeconds(8), System::nanoTime),
                        UUID.randomUUID().toString(), "push"),
                UUID.randomUUID());
        assertEquals(WebhookAdmissionService.Outcome.ACCEPTED, third.outcome());

        new TransactionTemplate(txManager).executeWithoutResult(tx -> {
            bindTenant(f.tenant());
            Number deliveries = (Number) em.createNativeQuery(
                    "SELECT count(*) FROM repository.webhook_deliveries WHERE tenant_id = :t")
                    .setParameter("t", f.tenant()).getSingleResult();
            Number occurrences = (Number) em.createNativeQuery(
                    "SELECT count(*) FROM repository.webhook_occurrences WHERE tenant_id = :t")
                    .setParameter("t", f.tenant()).getSingleResult();
            Number outboxRows = (Number) em.createNativeQuery(
                    "SELECT count(*) FROM repository.repository_event_outbox WHERE tenant_id = :t")
                    .setParameter("t", f.tenant()).getSingleResult();
            Number targetGen = (Number) em.createNativeQuery(
                    "SELECT target_generation FROM repository.source_target_heads WHERE tenant_id = :t AND repository_connection_id = :r")
                    .setParameter("t", f.tenant()).setParameter("r", f.repoId()).getSingleResult();

            assertEquals(3L, deliveries.longValue());
            assertEquals(3L, occurrences.longValue());
            assertEquals(3L, outboxRows.longValue());
            assertEquals(3L, targetGen.longValue());
        });
    }

    @Test
    void rollsBackAllTablesOnFenceMismatchAndSkipsOutboxOnLifecycleInvalidation() {
        Fixture f = createFixture();
        // Policy revision mismatch must roll back delivery receipt + observation + occurrence + outbox
        assertThrows(RuntimeException.class, () -> admission.admit(
                new PreparedWebhook(List.of(pushProposal(f, SHA_A, SHA_B, 0L, f.policyRev() + 99)),
                        new com.livingdocs.model.SourceRequestDeadline(java.time.Duration.ofSeconds(8), System::nanoTime),
                        UUID.randomUUID().toString(), "push"),
                UUID.randomUUID()));

        new TransactionTemplate(txManager).executeWithoutResult(tx -> {
            bindTenant(f.tenant());
            Number deliveries = (Number) em.createNativeQuery(
                    "SELECT count(*) FROM repository.webhook_deliveries WHERE tenant_id = :t")
                    .setParameter("t", f.tenant()).getSingleResult();
            assertEquals(0L, deliveries.longValue());
        });

        // Lifecycle-only invalidation writes occurrence without outbox
        var lifecycleProposal = new Proposal(
                new WebhookBindingDirectory.Binding(f.tenant(), f.workspace(), f.repoId()),
                TargetKind.BRANCH,
                "refs/heads/main",
                null,
                null,
                null,
                null,
                f.externalRepoId(),
                false,
                true,
                f.configRev(),
                f.bindingRev(),
                f.policyRev(),
                0L,
                Instant.now().plusSeconds(10),
                f.githubId(),
                new RepositoryIdentity(f.externalRepoId(), "livingdocs-org", "livingdocs-core"),
                null);
        var lifecycleResult = admission.admit(
                new PreparedWebhook(List.of(lifecycleProposal),
                        new com.livingdocs.model.SourceRequestDeadline(java.time.Duration.ofSeconds(8), System::nanoTime),
                        UUID.randomUUID().toString(), "push"),
                UUID.randomUUID());
        assertEquals(WebhookAdmissionService.Outcome.IGNORED, lifecycleResult.outcome());
        assertEquals(0, lifecycleResult.acceptedCount());

        new TransactionTemplate(txManager).executeWithoutResult(tx -> {
            bindTenant(f.tenant());
            Number occurrences = (Number) em.createNativeQuery(
                    "SELECT count(*) FROM repository.webhook_occurrences WHERE tenant_id = :t AND disposition = 'LIFECYCLE_INVALIDATED' AND target_kind = 'TRACKED_BRANCH'")
                    .setParameter("t", f.tenant()).getSingleResult();
            Number outboxRows = (Number) em.createNativeQuery(
                    "SELECT count(*) FROM repository.repository_event_outbox WHERE tenant_id = :t")
                    .setParameter("t", f.tenant()).getSingleResult();
            assertEquals(1L, occurrences.longValue());
            assertEquals(0L, outboxRows.longValue());
        });
    }

    @Test
    void enforcesTenantRlsImmutabilityConcurrentClaimAndLeaseFencing() throws Exception {
        Fixture f1 = createFixture();
        Fixture f2 = createFixture();

        admission.admit(
                new PreparedWebhook(List.of(pushProposal(f1, SHA_A, SHA_B, 0L, f1.policyRev())),
                        new com.livingdocs.model.SourceRequestDeadline(java.time.Duration.ofSeconds(8), System::nanoTime),
                        UUID.randomUUID().toString(), "push"),
                UUID.randomUUID());
        admission.admit(
                new PreparedWebhook(List.of(pushProposal(f2, SHA_A, SHA_C, 0L, f2.policyRev())),
                        new com.livingdocs.model.SourceRequestDeadline(java.time.Duration.ofSeconds(8), System::nanoTime),
                        UUID.randomUUID().toString(), "push"),
                UUID.randomUUID());

        // Cross-tenant RLS isolation for ld_s02_app across deliveries, occurrences, and outbox
        new TransactionTemplate(txManager).executeWithoutResult(tx -> {
            bindTenant(f1.tenant());
            assertEquals(0L, ((Number) em.createNativeQuery(
                    "SELECT count(*) FROM repository.webhook_deliveries WHERE tenant_id = :t")
                    .setParameter("t", f2.tenant()).getSingleResult()).longValue());
            assertEquals(0L, ((Number) em.createNativeQuery(
                    "SELECT count(*) FROM repository.webhook_occurrences WHERE tenant_id = :t")
                    .setParameter("t", f2.tenant()).getSingleResult()).longValue());
            assertEquals(0L, ((Number) em.createNativeQuery(
                    "SELECT count(*) FROM repository.repository_event_outbox WHERE tenant_id = :t")
                    .setParameter("t", f2.tenant()).getSingleResult()).longValue());
        });

        // No direct UPDATE privilege for ld_s02_app (isolated rollback transaction)
        assertThrows(RuntimeException.class, () -> new TransactionTemplate(txManager).executeWithoutResult(tx -> {
            bindTenant(f1.tenant());
            em.createNativeQuery(
                    "UPDATE repository.repository_event_outbox SET status = 'PUBLISHED' WHERE tenant_id = :t")
                    .setParameter("t", f1.tenant()).executeUpdate();
        }));

        // Immutability trigger rejects payload/event_id mutation even by table owner ld_s02_migrator
        String jdbcUrl = DATABASE != null ? DATABASE.getJdbcUrl() : System.getenv("DB_URL");
        String migratorUser = DATABASE != null ? "ld_s02_migrator" : System.getenv("FLYWAY_USERNAME");
        String migratorPass = DATABASE != null ? "test-only" : System.getenv("FLYWAY_PASSWORD");
        try (var migratorConn = DriverManager.getConnection(jdbcUrl, migratorUser, migratorPass)) {
            SQLException immutableEx = assertThrows(SQLException.class, () -> {
                try (var stmt = migratorConn.prepareStatement(
                        "UPDATE repository.repository_event_outbox SET payload = '{}'::jsonb WHERE tenant_id = ?")) {
                    stmt.setObject(1, f1.tenant());
                    stmt.executeUpdate();
                }
            });
            assertTrue(immutableEx.getMessage().contains("immutable fields cannot be modified"),
                    "Unexpected trigger message: " + immutableEx.getMessage());
        }

        // Concurrent SKIP LOCKED claim returns disjoint batches across workers
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<List<com.livingdocs.kafka.OutboxEventPublisher.OutboxRecord>> claim1 =
                    () -> outboxRepository.claim("worker-1", 1, 30);
            Callable<List<com.livingdocs.kafka.OutboxEventPublisher.OutboxRecord>> claim2 =
                    () -> outboxRepository.claim("worker-2", 1, 30);
            Future<List<com.livingdocs.kafka.OutboxEventPublisher.OutboxRecord>> r1 = pool.submit(claim1);
            Future<List<com.livingdocs.kafka.OutboxEventPublisher.OutboxRecord>> r2 = pool.submit(claim2);

            var batch1 = r1.get();
            var batch2 = r2.get();
            Set<UUID> claimedIds = new HashSet<>();
            batch1.forEach(r -> claimedIds.add(r.outboxId()));
            batch2.forEach(r -> claimedIds.add(r.outboxId()));
            assertEquals(batch1.size() + batch2.size(), claimedIds.size());
            assertFalse(claimedIds.isEmpty());

            // Stale lease token cannot complete claimed row
            var firstClaimed = batch1.isEmpty() ? batch2.getFirst() : batch1.getFirst();
            assertFalse(outboxRepository.complete(firstClaimed.outboxId(), UUID.randomUUID(), 0, 1L));
            assertTrue(outboxRepository.complete(firstClaimed.outboxId(), firstClaimed.leaseToken(), 0, 1L));
        } finally {
            pool.shutdownNow();
        }

        // Expired IN_PROGRESS lease recovery & max_attempts exhaustion guard
        Fixture f3 = createFixture();
        admission.admit(
                new PreparedWebhook(List.of(pushProposal(f3, SHA_A, SHA_B, 0L, f3.policyRev())),
                        new com.livingdocs.model.SourceRequestDeadline(java.time.Duration.ofSeconds(8), System::nanoTime),
                        UUID.randomUUID().toString(), "push"),
                UUID.randomUUID());
        var leaseClaimed = outboxRepository.claim("crash-worker-1", 10, 1).stream()
                .filter(r -> r.tenantId().equals(f3.tenant())).findFirst().orElseThrow();
        Thread.sleep(1100);
        var reclaimed = outboxRepository.claim("recovery-worker-2", 10, 30).stream()
                .filter(r -> r.tenantId().equals(f3.tenant())).findFirst().orElseThrow();
        assertNotEquals(leaseClaimed.leaseToken(), reclaimed.leaseToken());
        assertEquals(2, reclaimed.attemptCount());

        // Simulate expired lease when attempt_count already reached max_attempts -> dead-lettered, never reclaimed
        try (var migratorConn = DriverManager.getConnection(jdbcUrl, migratorUser, migratorPass);
             var stmt = migratorConn.prepareStatement("""
                     UPDATE repository.repository_event_outbox
                     SET attempt_count = max_attempts, lease_expires_at = now() - interval '5 seconds'
                     WHERE outbox_id = ?
                     """)) {
            stmt.setObject(1, reclaimed.outboxId());
            stmt.executeUpdate();
        }
        assertTrue(outboxRepository.claim("recovery-worker-3", 10, 30).stream()
                .noneMatch(r -> r.tenantId().equals(f3.tenant())));
        new TransactionTemplate(txManager).executeWithoutResult(tx -> {
            bindTenant(f3.tenant());
            Object[] row = (Object[]) em.createNativeQuery("""
                    SELECT status, last_error_code, dead_lettered_at
                    FROM repository.repository_event_outbox WHERE outbox_id = :id
                    """).setParameter("id", reclaimed.outboxId()).getSingleResult();
            assertEquals("DEAD", row[0]);
            assertEquals("LEASE_EXHAUSTED", row[1]);
            assertNotNull(row[2]);
        });
    }
}
