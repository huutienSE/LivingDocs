package com.livingdocs.repository;

import static org.junit.jupiter.api.Assertions.*;

import com.livingdocs.RepositoryIntegrationServiceApplication;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryConnectionStatus;
import com.livingdocs.model.RepositoryReauthorizeResult;
import com.livingdocs.model.SourceScope;
import com.livingdocs.model.VerifiedRepositoryEvidence;
import com.livingdocs.service.RepositoryBindingService;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Real PostgreSQL 17 + Flyway V14 + ld_s02_app RLS tests for RepositoryReauthorizationStore. */
@SpringBootTest(
        classes = RepositoryIntegrationServiceApplication.class,
        properties = {
                "spring.config.import=",
                "livingdocs.source.lookup.github-ready-statuses=CONNECTED"
        })
@ActiveProfiles("db")
class RepositoryReauthorizationPersistenceTests {

    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_liv159_db")
                    .withUsername("postgres").withPassword("test-only");

    static {
        if (DATABASE != null) {
            DATABASE.start();
            try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), "postgres", "test-only");
                 var statement = connection.createStatement()) {
                statement.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                statement.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                statement.execute("GRANT CONNECT ON DATABASE s02_liv159_db TO ld_s02_migrator, ld_s02_app");
                statement.execute("CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator");
                statement.execute("GRANT USAGE ON SCHEMA repository TO ld_s02_app");
            } catch (SQLException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    @Autowired
    private RepositoryReauthorizationStore store;

    @Autowired
    private RepositoryDisconnectionStore disconnectionStore;

    @Autowired
    private RepositoryBindingService bindingService;

    @Autowired
    private WebhookBindingDirectory webhookDirectory;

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
    void reauthorizesDisconnectedRepoRestoresWebhookAdvancesRevisionsAndPreservesGrantIsolation() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID wsCore = UUID.randomUUID();
        UUID wsAnalytics = UUID.randomUUID();
        UUID actor = UUID.randomUUID();

        UUID gh1 = seedGithub(tenant, "9001", "github-app://secret/9001", "CONNECTED");
        UUID repoA = seedRepo(tenant, wsCore, gh1, "987654", "acme/payment-api", "DISCONNECTED");
        UUID repoA2 = seedRepo(tenant, wsAnalytics, gh1, "987654", "acme/payment-api", "ACTIVE");
        long oldBindingRev = readBindingRevision(tenant, repoA);
        assertEquals(1, webhookDirectory.lookup("9001", "987654").stream().filter(b -> b.tenant().equals(tenant)).count());

        UUID ctx1 = seedAuthorizedContext(tenant, wsCore, actor, "12345", "v1");
        VerifiedRepositoryEvidence ev1 = new VerifiedRepositoryEvidence(
                ctx1, 2L, "12345", "v1", Instant.now().plusSeconds(300),
                "9001", "github-app://secret/9001-rotated", "987654", "acme/payment-api", "main");

        RepositoryReauthorizeResult result = store.reauthorize(tenant, wsCore, repoA, actor, ev1, "corr-liv159-1");

        assertEquals(RepositoryConnectionStatus.ACTIVE, result.getStatus());
        assertTrue(result.getBindingRevision() > oldBindingRev);
        assertEquals(2, webhookDirectory.lookup("9001", "987654").stream().filter(b -> b.tenant().equals(tenant)).count());
        assertEquals("REAUTHORIZED", readLatestAuditOutcome(tenant, repoA));

        // Live binding lookup sees new binding_revision (old S01 Grant binding_revision is stale)
        var liveBinding = bindingService.verify(new SourceScope(tenant, wsCore), repoA);
        assertEquals(result.getBindingRevision(), liveBinding.getBindingRevision());
        assertNotEquals(oldBindingRev, liveBinding.getBindingRevision());

        // Retry with same consumed context fails with AUTHORIZATION_CONTEXT_CONSUMED and preserves ACTIVE + rotated credential
        RepositoryConnectionException retry = assertThrows(RepositoryConnectionException.class, () ->
                store.reauthorize(tenant, wsCore, repoA, actor, ev1, "corr-liv159-2"));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_CONTEXT_CONSUMED, retry.getError());
        assertEquals("github-app://secret/9001-rotated", readCredentialRef(tenant, gh1));

        // Reauthorize ACTIVE -> ACTIVE switching to a new installation still advances revisions
        UUID ctx2 = seedAuthorizedContext(tenant, wsCore, actor, "12345", "v1");
        VerifiedRepositoryEvidence ev2 = new VerifiedRepositoryEvidence(
                ctx2, 2L, "12345", "v1", Instant.now().plusSeconds(300),
                "9002", "github-app://secret/9002", "987654", "acme/payments-v2", "trunk");
        RepositoryReauthorizeResult switched = store.reauthorize(tenant, wsCore, repoA, actor, ev2, "corr-liv159-3");
        assertNotEquals(result.getConfigRevision(), switched.getConfigRevision());
        assertTrue(switched.getBindingRevision() > result.getBindingRevision());
        assertNotEquals(gh1, switched.getGithubConnectionId());
        assertEquals("acme/payments-v2", switched.getRepositoryFullName());

        // Sibling repoA2 on gh1 remains unaffected
        assertEquals(1, webhookDirectory.lookup("9001", "987654").stream().filter(b -> b.tenant().equals(tenant)).count());
        assertEquals(1, webhookDirectory.lookup("9002", "987654").stream().filter(b -> b.tenant().equals(tenant)).count());
    }

    @Test
    void rejectsMismatchedRepoIdWithoutConsumingContextAndHandlesConcurrentReauthorize() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID wsCore = UUID.randomUUID();
        UUID actor = UUID.randomUUID();

        UUID gh1 = seedGithub(tenant, "9003", "github-app://secret/9003", "CONNECTED");
        UUID repoA = seedRepo(tenant, wsCore, gh1, "987654", "acme/payment-api", "REAUTHORIZATION_REQUIRED");
        UUID ctxSwap = seedAuthorizedContext(tenant, wsCore, actor, "12345", "v1");

        VerifiedRepositoryEvidence wrongRepo = new VerifiedRepositoryEvidence(
                ctxSwap, 2L, "12345", "v1", Instant.now().plusSeconds(300),
                "9003", "github-app://secret/new", "987655", "acme/billing-sdk", "main");
        RepositoryConnectionException swapEx = assertThrows(RepositoryConnectionException.class, () ->
                store.reauthorize(tenant, wsCore, repoA, actor, wrongRepo, "corr-swap"));
        assertEquals(RepositoryConnectionError.REPOSITORY_IDENTITY_MISMATCH, swapEx.getError());
        assertEquals("github-app://secret/9003", readCredentialRef(tenant, gh1));
        assertEquals("AUTHORIZED", readContextStatus(tenant, ctxSwap));

        // Concurrent reauthorize with same context: exactly one succeeds, one fails with AUTHORIZATION_CONTEXT_CONSUMED
        UUID ctxRace = seedAuthorizedContext(tenant, wsCore, actor, "12345", "v1");
        VerifiedRepositoryEvidence raceEv = new VerifiedRepositoryEvidence(
                ctxRace, 2L, "12345", "v1", Instant.now().plusSeconds(300),
                "9003", "github-app://secret/9003", "987654", "acme/payment-api", "main");
        try (var pool = Executors.newFixedThreadPool(2)) {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);
            Future<String> f1 = pool.submit(() -> runConcurrent(ready, go, tenant, wsCore, repoA, actor, raceEv, "c1"));
            Future<String> f2 = pool.submit(() -> runConcurrent(ready, go, tenant, wsCore, repoA, actor, raceEv, "c2"));
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            String r1 = f1.get(10, TimeUnit.SECONDS);
            String r2 = f2.get(10, TimeUnit.SECONDS);
            assertTrue(("OK".equals(r1) && "AUTHORIZATION_CONTEXT_CONSUMED".equals(r2))
                    || ("OK".equals(r2) && "AUTHORIZATION_CONTEXT_CONSUMED".equals(r1)),
                    "Unexpected concurrent outcomes: " + r1 + " / " + r2);
        }
    }

    @Test
    void rejectsDeletedAndHandlesConcurrentNewInstallationAndDisconnectRace() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID wsCore = UUID.randomUUID();
        UUID actor = UUID.randomUUID();

        UUID gh1 = seedGithub(tenant, "9004", "github-app://secret/9004", "CONNECTED");
        UUID deletedRepo = seedRepo(tenant, wsCore, gh1, "987650", "acme/deleted-api", "DELETED");
        assertTrue(store.findTarget(tenant, deletedRepo).isEmpty());
        UUID ctxDeleted = seedAuthorizedContext(tenant, wsCore, actor, "12345", "v1");
        VerifiedRepositoryEvidence deletedEv = new VerifiedRepositoryEvidence(
                ctxDeleted, 2L, "12345", "v1", Instant.now().plusSeconds(300),
                "9004", "github-app://secret/9004", "987650", "acme/deleted-api", "main");
        RepositoryConnectionException deletedEx = assertThrows(RepositoryConnectionException.class, () ->
                store.reauthorize(tenant, wsCore, deletedRepo, actor, deletedEv, "corr-del"));
        assertEquals(RepositoryConnectionError.REPOSITORY_NOT_FOUND, deletedEx.getError());
        assertEquals("AUTHORIZED", readContextStatus(tenant, ctxDeleted));

        // Concurrent reauthorize switching two repos to the same brand-new installationId 9005
        UUID repoA = seedRepo(tenant, wsCore, gh1, "987651", "acme/repo-a", "DISCONNECTED");
        UUID repoB = seedRepo(tenant, wsCore, gh1, "987652", "acme/repo-b", "DISCONNECTED");
        UUID ctxA = seedAuthorizedContext(tenant, wsCore, actor, "12345", "v1");
        UUID ctxB = seedAuthorizedContext(tenant, wsCore, actor, "12345", "v1");
        VerifiedRepositoryEvidence evA = new VerifiedRepositoryEvidence(
                ctxA, 2L, "12345", "v1", Instant.now().plusSeconds(300),
                "9005", "github-app://secret/9005", "987651", "acme/repo-a", "main");
        VerifiedRepositoryEvidence evB = new VerifiedRepositoryEvidence(
                ctxB, 2L, "12345", "v1", Instant.now().plusSeconds(300),
                "9005", "github-app://secret/9005", "987652", "acme/repo-b", "main");
        try (var pool = Executors.newFixedThreadPool(2)) {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);
            Future<String> f1 = pool.submit(() -> runConcurrent(ready, go, tenant, wsCore, repoA, actor, evA, "c-new-a"));
            Future<String> f2 = pool.submit(() -> runConcurrent(ready, go, tenant, wsCore, repoB, actor, evB, "c-new-b"));
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            assertEquals("OK", f1.get(10, TimeUnit.SECONDS));
            assertEquals("OK", f2.get(10, TimeUnit.SECONDS));
        }

        // Concurrent reauthorize vs disconnect on repoA completes cleanly without deadlock
        UUID ctxRace = seedAuthorizedContext(tenant, wsCore, actor, "12345", "v1");
        VerifiedRepositoryEvidence evRace = new VerifiedRepositoryEvidence(
                ctxRace, 2L, "12345", "v1", Instant.now().plusSeconds(300),
                "9005", "github-app://secret/9005", "987651", "acme/repo-a", "main");
        try (var pool = Executors.newFixedThreadPool(2)) {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);
            Future<String> fReauth = pool.submit(() -> runConcurrent(ready, go, tenant, wsCore, repoA, actor, evRace, "c-race-r"));
            Future<String> fDisc = pool.submit(() -> {
                ready.countDown();
                go.await(5, TimeUnit.SECONDS);
                disconnectionStore.disconnect(tenant, wsCore, repoA, actor, "concurrent-test", "c-race-d");
                return "OK";
            });
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            assertEquals("OK", fReauth.get(10, TimeUnit.SECONDS));
            assertEquals("OK", fDisc.get(10, TimeUnit.SECONDS));
        }
    }

    private String runConcurrent(CountDownLatch ready, CountDownLatch go, UUID tenant, UUID ws,
                                 UUID repo, UUID actor, VerifiedRepositoryEvidence ev, String corr) throws Exception {
        ready.countDown();
        go.await(5, TimeUnit.SECONDS);
        try {
            store.reauthorize(tenant, ws, repo, actor, ev, corr);
            return "OK";
        } catch (RepositoryConnectionException ex) {
            return ex.getError().name();
        }
    }

    private UUID seedGithub(UUID tenantId, String installationRef, String credRef, String status) throws SQLException {
        UUID id = UUID.randomUUID();
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (var ps = c.prepareStatement("SELECT set_config('app.tenant_id', ?, true)")) {
                ps.setString(1, tenantId.toString());
                ps.execute();
            }
            try (var ins = c.prepareStatement("""
                    INSERT INTO repository.github_connections
                        (github_connection_id, tenant_id, external_installation_ref, credential_ref, status, connected_at)
                    VALUES (?, ?, ?, ?, ?, NOW())
                    """)) {
                ins.setObject(1, id);
                ins.setObject(2, tenantId);
                ins.setString(3, installationRef);
                ins.setString(4, credRef);
                ins.setString(5, status);
                ins.executeUpdate();
            }
            c.commit();
        }
        return id;
    }

    private UUID seedRepo(UUID tenantId, UUID workspaceId, UUID githubId,
                          String externalRepoId, String fullName, String status) throws SQLException {
        UUID id = UUID.randomUUID();
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (var ps = c.prepareStatement("SELECT set_config('app.tenant_id', ?, true)")) {
                ps.setString(1, tenantId.toString());
                ps.execute();
            }
            try (var ins = c.prepareStatement("""
                    INSERT INTO repository.repository_connections
                        (repository_connection_id, tenant_id, workspace_id, github_connection_id,
                         external_repo_id, repository_full_name, default_branch, status)
                    VALUES (?, ?, ?, ?, ?, ?, 'main', ?)
                    """)) {
                ins.setObject(1, id);
                ins.setObject(2, tenantId);
                ins.setObject(3, workspaceId);
                ins.setObject(4, githubId);
                ins.setString(5, externalRepoId);
                ins.setString(6, fullName);
                ins.setString(7, status);
                ins.executeUpdate();
            }
            c.commit();
        }
        return id;
    }

    private UUID seedAuthorizedContext(UUID tenantId, UUID workspaceId, UUID actorId,
                                       String appId, String appConfigVersion) throws SQLException {
        UUID id = UUID.randomUUID();
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (var ps = c.prepareStatement("SELECT set_config('app.tenant_id', ?, true)")) {
                ps.setString(1, tenantId.toString());
                ps.execute();
            }
            try (var ins = c.prepareStatement("""
                    INSERT INTO repository.github_authorization_contexts
                        (context_id, tenant_id, workspace_id, actor_identity_id, app_id, app_config_version,
                         status, row_revision, state_digest, browser_nonce_digest, state_key_version,
                         credential_key_version, github_user_id, secret_payload, expires_at, token_expires_at)
                    VALUES (?, ?, ?, ?, ?, ?, 'AUTHORIZED', 2, repeat('a', 64), repeat('b', 64), 'v1',
                            'v1', '999', 'enc-payload', NOW() + INTERVAL '5 minutes', NOW() + INTERVAL '10 minutes')
                    """)) {
                ins.setObject(1, id);
                ins.setObject(2, tenantId);
                ins.setObject(3, workspaceId);
                ins.setObject(4, actorId);
                ins.setString(5, appId);
                ins.setString(6, appConfigVersion);
                ins.executeUpdate();
            }
            c.commit();
        }
        return id;
    }

    private long readBindingRevision(UUID tenantId, UUID repoId) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (var ps = c.prepareStatement("SELECT set_config('app.tenant_id', ?, true)")) {
                ps.setString(1, tenantId.toString());
                ps.execute();
            }
            try (var q = c.prepareStatement("SELECT binding_revision FROM repository.repository_connections WHERE repository_connection_id = ?")) {
                q.setObject(1, repoId);
                try (var rs = q.executeQuery()) {
                    rs.next();
                    long rev = rs.getLong(1);
                    c.commit();
                    return rev;
                }
            }
        }
    }

    private String readLatestAuditOutcome(UUID tenantId, UUID repoId) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (var ps = c.prepareStatement("SELECT set_config('app.tenant_id', ?, true)")) {
                ps.setString(1, tenantId.toString());
                ps.execute();
            }
            try (var q = c.prepareStatement("""
                    SELECT outcome FROM repository.repository_connection_audits
                    WHERE repository_connection_id = ? ORDER BY occurred_at DESC LIMIT 1
                    """)) {
                q.setObject(1, repoId);
                try (var rs = q.executeQuery()) {
                    rs.next();
                    String outcome = rs.getString(1);
                    c.commit();
                    return outcome;
                }
            }
        }
    }

    private String readCredentialRef(UUID tenantId, UUID githubId) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (var ps = c.prepareStatement("SELECT set_config('app.tenant_id', ?, true)")) {
                ps.setString(1, tenantId.toString());
                ps.execute();
            }
            try (var q = c.prepareStatement("SELECT credential_ref FROM repository.github_connections WHERE github_connection_id = ?")) {
                q.setObject(1, githubId);
                try (var rs = q.executeQuery()) {
                    rs.next();
                    String ref = rs.getString(1);
                    c.commit();
                    return ref;
                }
            }
        }
    }

    private String readContextStatus(UUID tenantId, UUID contextId) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (var ps = c.prepareStatement("SELECT set_config('app.tenant_id', ?, true)")) {
                ps.setString(1, tenantId.toString());
                ps.execute();
            }
            try (var q = c.prepareStatement("SELECT status FROM repository.github_authorization_contexts WHERE context_id = ?")) {
                q.setObject(1, contextId);
                try (var rs = q.executeQuery()) {
                    rs.next();
                    String status = rs.getString(1);
                    c.commit();
                    return status;
                }
            }
        }
    }
}
