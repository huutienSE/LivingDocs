package com.livingdocs.repository;

import static org.junit.jupiter.api.Assertions.*;

import com.livingdocs.RepositoryIntegrationServiceApplication;
import com.livingdocs.client.GitHubInstallationTokenProvider;
import com.livingdocs.client.GitHubSourceClient;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.exception.SourceApiError;
import com.livingdocs.exception.SourceApiException;
import com.livingdocs.model.RepositoryConnectionAccessLevel;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryConnectionStatus;
import com.livingdocs.model.RepositoryDisconnectOutcome;
import com.livingdocs.model.RepositoryDisconnectResult;
import com.livingdocs.model.SourceRequestDeadline;
import com.livingdocs.model.SourceScope;
import com.livingdocs.service.RepositoryBindingService;
import com.livingdocs.service.WebhookAdmissionService;
import com.livingdocs.service.impl.SourceRequestExecutor;
import com.livingdocs.service.impl.WebhookFoundationImpl;
import com.livingdocs.webhook.PreparedWebhook;
import com.livingdocs.webhook.VerifiedWebhookParser;
import com.livingdocs.webhook.WebhookClassifier;
import com.livingdocs.webhook.WebhookFoundation;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Real PostgreSQL 17 + Flyway V13 + ld_s02_app RLS tests for RepositoryDisconnectionStore and webhook fanout. */
@SpringBootTest(
        classes = RepositoryIntegrationServiceApplication.class,
        properties = {
                "spring.config.import=",
                "livingdocs.source.lookup.github-ready-statuses=CONNECTED"
        })
@ActiveProfiles("db")
class RepositoryDisconnectionPersistenceTests {

    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_liv158_db")
                    .withUsername("postgres").withPassword("test-only");

    static {
        if (DATABASE != null) {
            DATABASE.start();
            try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), "postgres", "test-only");
                 var statement = connection.createStatement()) {
                statement.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                statement.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                statement.execute("GRANT CONNECT ON DATABASE s02_liv158_db TO ld_s02_migrator, ld_s02_app");
                statement.execute("CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator");
                statement.execute("GRANT USAGE ON SCHEMA repository TO ld_s02_app");
            } catch (SQLException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    @Autowired
    private RepositoryDisconnectionStore store;

    @Autowired
    private RepositoryBindingService bindingService;

    @Autowired
    private JpaConnectionLookup connectionLookup;

    @Autowired
    private WebhookBindingDirectory webhookDirectory;

    @Autowired
    private WebhookFoundation webhookFoundation;

    @Autowired
    private VerifiedWebhookParser webhookParser;

    @Autowired
    private RepositoryConnectionListStore listStore;

    @Autowired
    private TrackedBranchStore trackedBranchStore;

    @Autowired
    private EffectiveTriggerPolicyStore policyStore;

    @Autowired
    private WebhookAdmissionService webhookAdmission;

    @Autowired
    private SourceRequestExecutor sourceRequestExecutor;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private DataSource dataSource;

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        if (DATABASE == null) {
            return;
        }
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "ld_s02_app");
        registry.add("spring.datasource.password", () -> "test-only");
        registry.add("spring.flyway.url", DATABASE::getJdbcUrl);
        registry.add("spring.flyway.user", () -> "ld_s02_migrator");
        registry.add("spring.flyway.password", () -> "test-only");
        registry.add("spring.flyway.schemas", () -> "repository");
        registry.add("spring.flyway.default-schema", () -> "repository");
        registry.add("spring.flyway.create-schemas", () -> false);
    }

    @Test
    void disconnectsActiveConnectionAdvancesRevisionsPreservesSharedInstallAndAudits() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID wsCore = UUID.randomUUID();
        UUID wsAnalytics = UUID.randomUUID();
        UUID actor = UUID.randomUUID();

        UUID githubId = seedGithubConnection(tenant, "9001", "CONNECTED");
        SeededRepo repoA = seedRepositoryConnection(tenant, wsCore, githubId, "987654", "acme/payment-api", "ACTIVE");
        SeededRepo repoB = seedRepositoryConnection(tenant, wsCore, githubId, "987655", "acme/billing-sdk", "ACTIVE");
        SeededRepo repoA2 = seedRepositoryConnection(tenant, wsAnalytics, githubId, "987654", "acme/payment-api", "ACTIVE");
        seedTrackedBranch(tenant, repoA.id(), "refs/heads/main");
        String revBeforeDisconnect = readConfigRevision(tenant, repoA.id());

        RepositoryDisconnectResult first = store.disconnect(
                tenant, wsCore, repoA.id(), actor, "Move payment-api to another workspace", "corr-disc-1");

        assertEquals(RepositoryDisconnectOutcome.DISCONNECTED, first.getOutcome());
        assertEquals("DISCONNECTED", first.getStatus());
        assertNotNull(first.getDisconnectedAt());
        assertEquals("Move payment-api to another workspace", first.getReason());
        assertNotEquals(repoA.configRevision(), first.getConfigRevision());
        assertTrue(first.getBindingRevision() > repoA.bindingRevision());

        // Idempotent replay keeps status, timestamps, reason, revisions, and audit count unchanged
        RepositoryDisconnectResult replay = store.disconnect(
                tenant, wsCore, repoA.id(), actor, "Different reason on retry", "corr-disc-2");

        assertEquals(RepositoryDisconnectOutcome.ALREADY_DISCONNECTED, replay.getOutcome());
        assertEquals(first.getConfigRevision(), replay.getConfigRevision());
        assertEquals(first.getBindingRevision(), replay.getBindingRevision());
        assertEquals("Move payment-api to another workspace", replay.getReason());
        assertEquals(first.getDisconnectedAt(), replay.getDisconnectedAt());

        // Shared github_connection, sibling repoB, repoA2, and tracked_branches remain intact
        assertEquals("CONNECTED", readGithubStatus(tenant, githubId));
        assertEquals("ACTIVE", readRepoStatus(tenant, repoB.id()));
        assertEquals("ACTIVE", readRepoStatus(tenant, repoA2.id()));
        assertTrue(isTrackedBranchActive(tenant, repoA.id(), "refs/heads/main"));

        // Exactly 1 append-only REPOSITORY_DISCONNECT audit row recorded with actor, scope, reason, correlation, revisions
        assertAuditRecorded(
                tenant, wsCore, repoA.id(), actor,
                "Move payment-api to another workspace", "corr-disc-1",
                revBeforeDisconnect, first.getConfigRevision(),
                "ACTIVE", "DISCONNECTED");

        // Immediate effect across API-048, binding verify, source lookup, and API-057/058
        var adminPage = listStore.findPage(tenant, wsCore, RepositoryConnectionAccessLevel.ADMIN, Set.of(), 0, 20);
        assertEquals(2L, adminPage.getTotalElements());
        assertTrue(adminPage.getItems().stream()
                .anyMatch(item -> repoA.id().equals(item.getRepositoryConnectionId())
                        && RepositoryConnectionStatus.DISCONNECTED.equals(item.getStatus())));

        var consumerPage = listStore.findPage(
                tenant, wsCore, RepositoryConnectionAccessLevel.CONSUMER, Set.of(repoA.id(), repoB.id()), 0, 20);
        assertEquals(1L, consumerPage.getTotalElements());
        assertEquals(repoB.id(), consumerPage.getItems().getFirst().getRepositoryConnectionId());

        RepositoryConnectionException trackedEx = assertThrows(RepositoryConnectionException.class,
                () -> trackedBranchStore.read(tenant, repoA.id()));
        assertEquals(RepositoryConnectionError.REPOSITORY_NOT_FOUND, trackedEx.getError());

        SourceApiException bindingEx = assertThrows(SourceApiException.class,
                () -> bindingService.verify(new SourceScope(tenant, wsCore), repoA.id()));
        assertEquals(SourceApiError.CONNECTION_INACTIVE, bindingEx.getError());

        var lookedUp = connectionLookup.find(new SourceScope(tenant, wsCore), repoA.id()).orElseThrow();
        assertFalse(lookedUp.active());

        // V13 directory trigger removed repoA, kept repoA2 active
        List<WebhookBindingDirectory.Binding> bindings = webhookDirectory.lookup("9001", "987654").stream()
                .filter(b -> b.tenant().equals(tenant))
                .toList();
        assertEquals(1, bindings.size());
        assertEquals(repoA2.id(), bindings.getFirst().repository());
    }

    @Test
    void disconnectsInactiveAndReauthorizationRequiredButRejectsDeletedAndCrossTenant() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID otherTenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID githubId = seedGithubConnection(tenant, "9002", "CONNECTED");

        SeededRepo inactive = seedRepositoryConnection(tenant, workspace, githubId, "1001", "acme/inactive", "INACTIVE");
        SeededRepo reauth = seedRepositoryConnection(tenant, workspace, githubId, "1002", "acme/reauth", "REAUTHORIZATION_REQUIRED");
        SeededRepo deleted = seedRepositoryConnection(tenant, workspace, githubId, "1003", "acme/deleted", "DELETED");

        var r1 = store.disconnect(tenant, workspace, inactive.id(), actor, null, "corr-inact");
        assertEquals(RepositoryDisconnectOutcome.DISCONNECTED, r1.getOutcome());
        assertEquals("DISCONNECTED", r1.getStatus());
        assertNull(r1.getReason());

        var r2 = store.disconnect(tenant, workspace, reauth.id(), actor, "Reauth abandoned", "corr-reauth");
        assertEquals(RepositoryDisconnectOutcome.DISCONNECTED, r2.getOutcome());

        RepositoryConnectionException delScope = assertThrows(RepositoryConnectionException.class,
                () -> store.findScope(tenant, deleted.id()).orElseThrow(
                        () -> new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_NOT_FOUND)));
        assertEquals(RepositoryConnectionError.REPOSITORY_NOT_FOUND, delScope.getError());

        RepositoryConnectionException delEx = assertThrows(RepositoryConnectionException.class,
                () -> store.disconnect(tenant, workspace, deleted.id(), actor, null, "corr-del"));
        assertEquals(RepositoryConnectionError.REPOSITORY_NOT_FOUND, delEx.getError());

        // Cross-tenant isolation via RLS
        assertTrue(store.findScope(otherTenant, inactive.id()).isEmpty());
        RepositoryConnectionException crossEx = assertThrows(RepositoryConnectionException.class,
                () -> store.disconnect(otherTenant, workspace, inactive.id(), actor, null, "corr-cross"));
        assertEquals(RepositoryConnectionError.REPOSITORY_NOT_FOUND, crossEx.getError());
    }

    @Test
    void concurrentDisconnectionsProduceSingleTransitionAndSingleAudit() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID githubId = seedGithubConnection(tenant, "9003", "CONNECTED");
        SeededRepo repo = seedRepositoryConnection(tenant, workspace, githubId, "2001", "acme/race", "ACTIVE");

        var executor = Executors.newFixedThreadPool(2);
        var gate = new CountDownLatch(1);
        try {
            Future<RepositoryDisconnectResult> f1 = executor.submit(() -> {
                gate.await(5, TimeUnit.SECONDS);
                return store.disconnect(tenant, workspace, repo.id(), actor, "Thread 1", "corr-race-1");
            });
            Future<RepositoryDisconnectResult> f2 = executor.submit(() -> {
                gate.await(5, TimeUnit.SECONDS);
                return store.disconnect(tenant, workspace, repo.id(), actor, "Thread 2", "corr-race-2");
            });
            gate.countDown();

            List<RepositoryDisconnectResult> results = List.of(f1.get(10, TimeUnit.SECONDS), f2.get(10, TimeUnit.SECONDS));
            long newlyDisconnected = results.stream()
                    .filter(r -> r.getOutcome() == RepositoryDisconnectOutcome.DISCONNECTED)
                    .count();
            long alreadyDisconnected = results.stream()
                    .filter(r -> r.getOutcome() == RepositoryDisconnectOutcome.ALREADY_DISCONNECTED)
                    .count();

            assertEquals(1L, newlyDisconnected);
            assertEquals(1L, alreadyDisconnected);
            assertEquals(1, countDisconnectAudits(tenant, repo.id(), "ACTIVE", "DISCONNECTED"));
        } catch (ExecutionException ex) {
            fail("Concurrent disconnect failed unexpectedly", ex);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void concurrentDisconnectAndTrackedBranchReplaceDoNotDeadlockOrLoseDisconnect() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID githubId = seedGithubConnection(tenant, "9006", "CONNECTED");
        SeededRepo repo = seedRepositoryConnection(tenant, workspace, githubId, "2002", "acme/race-tb", "ACTIVE");

        var txTemplate = new TransactionTemplate(transactionManager);
        var executor = Executors.newFixedThreadPool(2);
        var gate = new CountDownLatch(1);
        try {
            Future<RepositoryDisconnectResult> disconnectFuture = executor.submit(() -> {
                gate.await(5, TimeUnit.SECONDS);
                return store.disconnect(tenant, workspace, repo.id(), actor, "Race disconnect", "corr-tb-race-1");
            });
            Future<String> replaceOutcomeFuture = executor.submit(() -> {
                gate.await(5, TimeUnit.SECONDS);
                try {
                    txTemplate.executeWithoutResult(status -> trackedBranchStore.replace(
                            tenant, repo.id(), repo.configRevision(), List.of("refs/heads/main"), actor, "corr-tb-race-2"));
                    return "REPLACED";
                } catch (RepositoryConnectionException ex) {
                    return ex.getError().name();
                }
            });
            gate.countDown();

            RepositoryDisconnectResult disconnectResult = disconnectFuture.get(10, TimeUnit.SECONDS);
            String replaceOutcome = replaceOutcomeFuture.get(10, TimeUnit.SECONDS);
            assertEquals(RepositoryDisconnectOutcome.DISCONNECTED, disconnectResult.getOutcome());
            assertTrue(Set.of("REPLACED", "REPOSITORY_NOT_FOUND", "CONFIG_CHANGED").contains(replaceOutcome),
                    "Unexpected replace outcome: " + replaceOutcome);
            assertEquals("DISCONNECTED", readRepoStatus(tenant, repo.id()));
            assertEquals(1, countDisconnectAudits(tenant, repo.id(), "ACTIVE", "DISCONNECTED"));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void webhookFoundationSkipsStaleInactiveDirectoryEntryWithoutBreakingIgnoredOutcome() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID githubId = seedGithubConnection(tenant, "9004", "CONNECTED");
        SeededRepo repo = seedRepositoryConnection(tenant, workspace, githubId, "3001", "acme/webhook-stale", "ACTIVE");
        store.disconnect(tenant, workspace, repo.id(), actor, "Disconnect before webhook", "corr-wh-1");

        // Simulate a stale directory row (e.g., if directory was out of sync) to verify WebhookFoundationImpl defense-in-depth
        insertStaleWebhookDirectoryRow(tenant, workspace, repo.id(), "9004", "3001");

        byte[] raw = """
                {
                  "installation": { "id": 9004 },
                  "repository": { "id": 3001 },
                  "ref": "refs/heads/main",
                  "created": false,
                  "deleted": false,
                  "forced": false,
                  "before": "1111111111111111111111111111111111111111",
                  "after": "2222222222222222222222222222222222222222"
                }
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] secret = "test-webhook-secret".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(secret, "HmacSHA256"));
        String signature = "sha256=" + java.util.HexFormat.of().formatHex(mac.doFinal(raw));

        String deliveryId = UUID.randomUUID().toString();
        var payload = webhookParser.parse(raw, signature, "push", deliveryId, secret);

        List<WebhookFoundation.Proposal> proposals = webhookFoundation.prepare(payload);
        assertTrue(proposals.isEmpty());

        var ignored = webhookAdmission.admit(
                new PreparedWebhook(
                        proposals,
                        new SourceRequestDeadline(Duration.ofSeconds(8), System::nanoTime),
                        deliveryId,
                        payload.event()),
                UUID.randomUUID());
        assertEquals(WebhookAdmissionService.Outcome.IGNORED, ignored.outcome());
        assertEquals(0, ignored.acceptedCount());
    }

    @Test
    void webhookFanoutSkipsDisconnectedRepoAndAdmitsActiveSiblingWorkspace() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID wsCore = UUID.randomUUID();
        UUID wsAnalytics = UUID.randomUUID();
        UUID actor = UUID.randomUUID();

        UUID githubId = seedGithubConnection(tenant, "9005", "CONNECTED");
        SeededRepo repoA = seedRepositoryConnection(tenant, wsCore, githubId, "3002", "acme/fanout", "ACTIVE");
        SeededRepo repoA2 = seedRepositoryConnection(tenant, wsAnalytics, githubId, "3002", "acme/fanout", "ACTIVE");
        seedTrackedBranch(tenant, repoA.id(), "refs/heads/main");
        seedTrackedBranch(tenant, repoA2.id(), "refs/heads/main");
        seedRepositoryPolicy(tenant, repoA2.id());

        store.disconnect(tenant, wsCore, repoA.id(), actor, "Disconnect ws-Core only", "corr-fanout-disc");
        // Simulate stale directory entry for repoA to exercise WebhookFoundationImpl + WebhookAdmissionService defense-in-depth
        insertStaleWebhookDirectoryRow(tenant, wsCore, repoA.id(), "9005", "3002");

        String shaBefore = "1111111111111111111111111111111111111111";
        String shaAfter = "2222222222222222222222222222222222222222";
        byte[] raw = """
                {
                  "installation": { "id": 9005 },
                  "repository": { "id": 3002 },
                  "ref": "refs/heads/main",
                  "created": false,
                  "deleted": false,
                  "forced": false,
                  "before": "%s",
                  "after": "%s"
                }
                """.formatted(shaBefore, shaAfter).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] secret = "test-webhook-secret".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(secret, "HmacSHA256"));
        String signature = "sha256=" + java.util.HexFormat.of().formatHex(mac.doFinal(raw));
        String deliveryId = UUID.randomUUID().toString();
        var payload = webhookParser.parse(raw, signature, "push", deliveryId, secret);

        var tokens = Mockito.mock(GitHubInstallationTokenProvider.class);
        var access = Mockito.mock(GitHubInstallationTokenProvider.RepositoryAccess.class);
        Mockito.when(access.getFullName()).thenReturn("acme/fanout");
        Mockito.when(tokens.openRepository(Mockito.any(), Mockito.eq("9005"), Mockito.eq("3002"), Mockito.any(), Mockito.any()))
                .thenReturn(access);

        var github = Mockito.mock(GitHubSourceClient.class);
        var commit = Mockito.mock(GitHubSourceClient.CommitObservation.class);
        Mockito.when(commit.getSha()).thenReturn(shaAfter);
        Mockito.when(github.readBranch(access, "refs/heads/main")).thenReturn(java.util.Optional.of(commit));

        var foundation = new WebhookFoundationImpl(
                webhookDirectory,
                trackedBranchStore,
                policyStore,
                tokens,
                github,
                connectionLookup,
                new WebhookClassifier(),
                sourceRequestExecutor);

        List<WebhookFoundation.Proposal> proposals = foundation.prepare(payload);
        assertEquals(1, proposals.size());
        assertEquals(repoA2.id(), proposals.getFirst().binding().repository());

        var admitted = webhookAdmission.admit(
                new PreparedWebhook(
                        proposals,
                        new SourceRequestDeadline(Duration.ofSeconds(8), System::nanoTime),
                        deliveryId,
                        payload.event()),
                UUID.randomUUID());
        assertEquals(WebhookAdmissionService.Outcome.ACCEPTED, admitted.outcome());
        assertEquals(1, admitted.acceptedCount());
        assertEquals(0, countWebhookRowsForRepo(tenant, "webhook_occurrences", repoA.id()));
        assertEquals(0, countWebhookRowsForRepo(tenant, "repository_event_outbox", repoA.id()));
        assertEquals(1, countWebhookRowsForRepo(tenant, "webhook_occurrences", repoA2.id()));
        assertEquals(1, countWebhookRowsForRepo(tenant, "repository_event_outbox", repoA2.id()));
    }

    private Connection appConnection(UUID tenant) throws SQLException {
        Connection conn = dataSource.getConnection();
        conn.setAutoCommit(false);
        try (var rls = conn.prepareStatement("SELECT set_config('app.tenant_id', ?, true)")) {
            rls.setString(1, tenant.toString());
            rls.execute();
        }
        return conn;
    }

    private Connection migratorConnection() throws SQLException {
        String jdbcUrl = DATABASE != null ? DATABASE.getJdbcUrl() : System.getenv("DB_URL");
        String migratorUser = DATABASE != null ? "ld_s02_migrator" : System.getenv("FLYWAY_USERNAME");
        String migratorPass = DATABASE != null ? "test-only" : System.getenv("FLYWAY_PASSWORD");
        return DriverManager.getConnection(jdbcUrl, migratorUser, migratorPass);
    }

    private UUID seedGithubConnection(UUID tenant, String installationRef, String status) throws SQLException {
        UUID id = UUID.randomUUID();
        try (var conn = appConnection(tenant)) {
            try (var ps = conn.prepareStatement("""
                     INSERT INTO repository.github_connections
                         (github_connection_id, tenant_id, external_installation_ref, credential_ref, status, connected_at)
                     VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP)
                     """)) {
                ps.setObject(1, id);
                ps.setObject(2, tenant);
                ps.setString(3, installationRef);
                ps.setString(4, "vault://github/" + installationRef);
                ps.setString(5, status);
                ps.executeUpdate();
            }
            conn.commit();
        }
        return id;
    }

    private SeededRepo seedRepositoryConnection(
            UUID tenant, UUID workspace, UUID githubId, String externalRepoId, String fullName, String status) throws SQLException {
        UUID id = UUID.randomUUID();
        try (var conn = appConnection(tenant)) {
            try (var ps = conn.prepareStatement("""
                     INSERT INTO repository.repository_connections
                         (repository_connection_id, tenant_id, workspace_id, github_connection_id,
                          external_repo_id, repository_full_name, default_branch, status)
                     VALUES (?, ?, ?, ?, ?, ?, 'main', ?)
                     """)) {
                ps.setObject(1, id);
                ps.setObject(2, tenant);
                ps.setObject(3, workspace);
                ps.setObject(4, githubId);
                ps.setString(5, externalRepoId);
                ps.setString(6, fullName);
                ps.setString(7, status);
                ps.executeUpdate();
            }
            try (var ps = conn.prepareStatement("""
                     SELECT concat('v1:', r.config_revision, ':', g.config_revision), r.binding_revision
                     FROM repository.repository_connections r
                     JOIN repository.github_connections g
                       ON g.tenant_id = r.tenant_id AND g.github_connection_id = r.github_connection_id
                     WHERE r.tenant_id = ? AND r.repository_connection_id = ?
                     """)) {
                ps.setObject(1, tenant);
                ps.setObject(2, id);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    SeededRepo seeded = new SeededRepo(id, rs.getString(1), rs.getLong(2));
                    conn.commit();
                    return seeded;
                }
            }
        }
    }

    private void seedTrackedBranch(UUID tenant, UUID repoId, String refName) throws SQLException {
        try (var conn = migratorConnection();
             var ps = conn.prepareStatement("""
                     INSERT INTO repository.tracked_branches (tenant_id, repository_connection_id, ref_name, active)
                     VALUES (?, ?, ?, true)
                     """)) {
            ps.setObject(1, tenant);
            ps.setObject(2, repoId);
            ps.setString(3, refName);
            ps.executeUpdate();
        }
    }

    private void seedRepositoryPolicy(UUID tenant, UUID repoId) throws SQLException {
        try (var conn = migratorConnection();
             var ps = conn.prepareStatement("""
                     INSERT INTO repository.trigger_policy_revisions (tenant_id, scope_type, scope_ref, revision, rules)
                     VALUES (?, 'REPOSITORY', ?, 1, CAST('{"prVerification":"MANDATORY","commitAutomation":true,"mergeAutomation":true}' AS jsonb))
                     """)) {
            ps.setObject(1, tenant);
            ps.setObject(2, repoId);
            ps.executeUpdate();
        }
    }

    private void insertStaleWebhookDirectoryRow(
            UUID tenant, UUID workspace, UUID repoId, String installationRef, String externalRepoId) throws SQLException {
        try (var conn = appConnection(tenant)) {
            try (var ps = conn.prepareStatement("""
                     INSERT INTO repository.webhook_binding_directory
                         (tenant_id, workspace_id, repository_connection_id, external_installation_ref, external_repo_id)
                     VALUES (?, ?, ?, ?, ?)
                     ON CONFLICT (tenant_id, repository_connection_id) DO NOTHING
                     """)) {
                ps.setObject(1, tenant);
                ps.setObject(2, workspace);
                ps.setObject(3, repoId);
                ps.setString(4, installationRef);
                ps.setString(5, externalRepoId);
                ps.executeUpdate();
            }
            conn.commit();
        }
    }

    private String readGithubStatus(UUID tenant, UUID githubId) throws SQLException {
        try (var conn = migratorConnection();
             var ps = conn.prepareStatement("""
                     SELECT status FROM repository.github_connections
                     WHERE tenant_id = ? AND github_connection_id = ?
                     """)) {
            ps.setObject(1, tenant);
            ps.setObject(2, githubId);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }

    private String readRepoStatus(UUID tenant, UUID repoId) throws SQLException {
        try (var conn = migratorConnection();
             var ps = conn.prepareStatement("""
                     SELECT status FROM repository.repository_connections
                     WHERE tenant_id = ? AND repository_connection_id = ?
                     """)) {
            ps.setObject(1, tenant);
            ps.setObject(2, repoId);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }

    private String readConfigRevision(UUID tenant, UUID repoId) throws SQLException {
        try (var conn = migratorConnection();
             var ps = conn.prepareStatement("""
                     SELECT concat('v1:', r.config_revision, ':', g.config_revision)
                     FROM repository.repository_connections r
                     JOIN repository.github_connections g
                       ON g.tenant_id = r.tenant_id AND g.github_connection_id = r.github_connection_id
                     WHERE r.tenant_id = ? AND r.repository_connection_id = ?
                     """)) {
            ps.setObject(1, tenant);
            ps.setObject(2, repoId);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }

    private boolean isTrackedBranchActive(UUID tenant, UUID repoId, String refName) throws SQLException {
        try (var conn = migratorConnection();
             var ps = conn.prepareStatement("""
                     SELECT active FROM repository.tracked_branches
                     WHERE tenant_id = ? AND repository_connection_id = ? AND ref_name = ?
                     """)) {
            ps.setObject(1, tenant);
            ps.setObject(2, repoId);
            ps.setString(3, refName);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getBoolean(1);
            }
        }
    }

    private int countDisconnectAudits(UUID tenant, UUID repoId, String statusBefore, String statusAfter) throws SQLException {
        try (var conn = appConnection(tenant)) {
            try (var ps = conn.prepareStatement("""
                     SELECT count(*) FROM repository.repository_connection_audits
                     WHERE tenant_id = ? AND repository_connection_id = ?
                       AND action = 'REPOSITORY_DISCONNECT'
                       AND outcome = 'DISCONNECTED'
                       AND status_before = ? AND status_after = ?
                     """)) {
                ps.setObject(1, tenant);
                ps.setObject(2, repoId);
                ps.setString(3, statusBefore);
                ps.setString(4, statusAfter);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    return rs.getInt(1);
                }
            }
        }
    }

    private void assertAuditRecorded(
            UUID tenant,
            UUID workspace,
            UUID repoId,
            UUID actor,
            String reason,
            String correlationId,
            String revBefore,
            String revAfter,
            String statusBefore,
            String statusAfter) throws SQLException {
        try (var conn = appConnection(tenant);
             var ps = conn.prepareStatement("""
                     SELECT workspace_id, actor_identity_id, reason, correlation_id,
                            config_revision_before, config_revision_after, status_before, status_after
                     FROM repository.repository_connection_audits
                     WHERE tenant_id = ? AND repository_connection_id = ?
                       AND action = 'REPOSITORY_DISCONNECT'
                       AND outcome = 'DISCONNECTED'
                     """)) {
            ps.setObject(1, tenant);
            ps.setObject(2, repoId);
            try (var rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(workspace, rs.getObject(1, UUID.class));
                assertEquals(actor, rs.getObject(2, UUID.class));
                assertEquals(reason, rs.getString(3));
                assertEquals(correlationId, rs.getString(4));
                assertEquals(revBefore, rs.getString(5));
                assertEquals(revAfter, rs.getString(6));
                assertEquals(statusBefore, rs.getString(7));
                assertEquals(statusAfter, rs.getString(8));
                assertFalse(rs.next(), "Expected exactly 1 disconnect audit row");
            }
        }
    }

    private int countWebhookRowsForRepo(UUID tenant, String table, UUID repoId) throws SQLException {
        try (var conn = appConnection(tenant);
             var ps = conn.prepareStatement(
                     "SELECT count(*) FROM repository." + table + " WHERE tenant_id = ? AND repository_connection_id = ?")) {
            ps.setObject(1, tenant);
            ps.setObject(2, repoId);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private record SeededRepo(UUID id, String configRevision, long bindingRevision) {
    }
}
