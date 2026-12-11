package com.livingdocs.repository;

import static org.junit.jupiter.api.Assertions.*;

import com.livingdocs.RepositoryIntegrationServiceApplication;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.RepositoryConnectOutcome;
import com.livingdocs.model.RepositoryConnectResult;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.VerifiedRepositoryEvidence;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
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

/** Real PostgreSQL 17 + Flyway migrations + ld_s02_app RLS tests for RepositoryConnectionStore. */
@SpringBootTest(
        classes = RepositoryIntegrationServiceApplication.class,
        properties = "spring.config.import=")
@ActiveProfiles("db")
class RepositoryConnectionPersistenceTests {

    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_liv152_db")
                    .withUsername("postgres").withPassword("test-only");

    static {
        if (DATABASE != null) {
            DATABASE.start();
            try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), "postgres", "test-only");
                 var statement = connection.createStatement()) {
                statement.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                statement.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                statement.execute("GRANT CONNECT ON DATABASE s02_liv152_db TO ld_s02_migrator, ld_s02_app");
                statement.execute("CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator");
                statement.execute("GRANT USAGE ON SCHEMA repository TO ld_s02_app");
            } catch (SQLException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    @Autowired
    private RepositoryConnectionStore store;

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
    void createsConnectionAuditAndConsumesContextWithoutTrackedBranches() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID contextId = seedAuthorizedContext(tenant, workspace, actor, "151", "cfg-v1");
        var evidence = evidence(contextId, "151", "cfg-v1", "183597993", "1463763176", "org/repo-one", "main");

        RepositoryConnectResult result = store.persistVerifiedConnection(tenant, workspace, actor, evidence, "corr-create-1");

        assertEquals(RepositoryConnectOutcome.CREATED, result.getOutcome());
        assertEquals("ACTIVE", result.getStatus());
        assertEquals(workspace, result.getWorkspaceId());
        assertEquals("1463763176", result.getExternalRepoId());
        assertEquals("org/repo-one", result.getRepositoryFullName());
        assertEquals("main", result.getDefaultBranch());
        assertNotNull(result.getRepositoryConnectionId());
        assertNotNull(result.getGithubConnectionId());
        assertNotNull(result.getCreatedAt());
        assertNotNull(result.getUpdatedAt());

        try (var conn = tenantConnection(tenant)) {
            assertEquals("CONNECTED", queryString(conn,
                    "select status from repository.github_connections where github_connection_id = ?",
                    result.getGithubConnectionId()));
            assertEquals("fixture.pem", queryString(conn,
                    "select credential_ref from repository.github_connections where github_connection_id = ?",
                    result.getGithubConnectionId()));
            assertEquals(0L, queryLong(conn,
                    "select count(*) from repository.tracked_branches where repository_connection_id = ?",
                    result.getRepositoryConnectionId()));
            assertEquals("CONSUMED", queryString(conn,
                    "select status from repository.github_authorization_contexts where context_id = ?",
                    contextId));
            assertNull(queryString(conn,
                    "select secret_payload from repository.github_authorization_contexts where context_id = ?",
                    contextId));
            assertNotNull(queryString(conn,
                    "select consumed_at::text from repository.github_authorization_contexts where context_id = ?",
                    contextId));
            try (var ps = conn.prepareStatement("""
                    select action, actor_identity_id, workspace_id, github_connection_id, repository_connection_id,
                           external_installation_ref, external_repo_id, outcome, correlation_id, occurred_at
                    from repository.repository_connection_audits
                    where repository_connection_id = ?
                    """)) {
                ps.setObject(1, result.getRepositoryConnectionId());
                try (var rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals("REPOSITORY_CONNECT", rs.getString("action"));
                    assertEquals(actor, rs.getObject("actor_identity_id", UUID.class));
                    assertEquals(workspace, rs.getObject("workspace_id", UUID.class));
                    assertEquals(result.getGithubConnectionId(), rs.getObject("github_connection_id", UUID.class));
                    assertEquals(result.getRepositoryConnectionId(), rs.getObject("repository_connection_id", UUID.class));
                    assertEquals("183597993", rs.getString("external_installation_ref"));
                    assertEquals("1463763176", rs.getString("external_repo_id"));
                    assertEquals("CREATED", rs.getString("outcome"));
                    assertEquals("corr-create-1", rs.getString("correlation_id"));
                    assertNotNull(rs.getTimestamp("occurred_at"));
                    assertFalse(rs.next());
                }
            }
        }
    }

    @Test
    void reusesGithubConnectionWithinTenantAndIsolatesAcrossTenantsWithRls() throws Exception {
        UUID tenantA = UUID.randomUUID();
        UUID tenantB = UUID.randomUUID();
        UUID ws1 = UUID.randomUUID();
        UUID ws2 = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        String sharedInstall = "88112233";

        UUID ctx1 = seedAuthorizedContext(tenantA, ws1, actor, "151", "cfg-v1");
        UUID ctx2 = seedAuthorizedContext(tenantA, ws2, actor, "151", "cfg-v1");
        UUID ctxB = seedAuthorizedContext(tenantB, ws1, actor, "151", "cfg-v1");

        var first = store.persistVerifiedConnection(tenantA, ws1, actor,
                evidence(ctx1, "151", "cfg-v1", sharedInstall, "1001", "org/a1", "main"), "corr-a1");
        var second = store.persistVerifiedConnection(tenantA, ws2, actor,
                evidence(ctx2, "151", "cfg-v1", sharedInstall, "1002", "org/a2", "main"), "corr-a2");
        var otherTenant = store.persistVerifiedConnection(tenantB, ws1, actor,
                evidence(ctxB, "151", "cfg-v1", sharedInstall, "1001", "org/a1", "main"), "corr-b1");

        assertEquals(first.getGithubConnectionId(), second.getGithubConnectionId());
        assertNotEquals(first.getGithubConnectionId(), otherTenant.getGithubConnectionId());
        assertNotEquals(first.getRepositoryConnectionId(), otherTenant.getRepositoryConnectionId());

        try (var connA = tenantConnection(tenantA)) {
            assertEquals(1L, queryLong(connA,
                    "select count(*) from repository.github_connections where tenant_id = ?", tenantA));
        }

        // Unscoped connection without app.tenant_id must see 0 rows due to RLS
        try (var unscoped = dataSource.getConnection()) {
            assertEquals(0L, queryLong(unscoped, "select count(*) from repository.github_connections"));
            assertEquals(0L, queryLong(unscoped, "select count(*) from repository.repository_connections"));
            assertEquals(0L, queryLong(unscoped, "select count(*) from repository.repository_connection_audits"));
            assertEquals(2L, queryDirectoryCount(unscoped, sharedInstall, "1001"));
            assertEquals(1L, queryDirectoryCount(unscoped, sharedInstall, "1002"));
        }

        // Wrong tenant scope must see 0 rows of tenantA
        try (var connB = tenantConnection(tenantB)) {
            assertEquals(0L, queryLong(connB,
                    "select count(*) from repository.repository_connections where repository_connection_id = ?",
                    first.getRepositoryConnectionId()));
            assertEquals(0L, queryLong(connB,
                    "select count(*) from repository.repository_connection_audits where repository_connection_id = ?",
                    first.getRepositoryConnectionId()));
        }
    }

    @Test
    void idempotentActiveRetryReturnsReusedWithoutCreatingDuplicateRow() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID ctx1 = seedAuthorizedContext(tenant, workspace, actor, "151", "cfg-v1");
        UUID ctx2 = seedAuthorizedContext(tenant, workspace, actor, "151", "cfg-v1");

        var created = store.persistVerifiedConnection(tenant, workspace, actor,
                evidence(ctx1, "151", "cfg-v1", "55001", "77001", "org/idem", "main"), "corr-idem-1");
        var reused = store.persistVerifiedConnection(tenant, workspace, actor,
                evidence(ctx2, "151", "cfg-v1", "55001", "77001", "org/idem", "main"), "corr-idem-2");

        assertEquals(RepositoryConnectOutcome.CREATED, created.getOutcome());
        assertEquals(RepositoryConnectOutcome.REUSED, reused.getOutcome());
        assertEquals(created.getRepositoryConnectionId(), reused.getRepositoryConnectionId());
        assertEquals(created.getGithubConnectionId(), reused.getGithubConnectionId());

        try (var conn = tenantConnection(tenant)) {
            assertEquals(1L, queryLong(conn,
                    "select count(*) from repository.repository_connections where external_repo_id = '77001'"));
            assertEquals(2L, queryLong(conn,
                    "select count(*) from repository.repository_connection_audits where repository_connection_id = ?",
                    created.getRepositoryConnectionId()));
        }
    }

    @Test
    void conflictingInstallationOrNonActiveStatusReturns409WithoutMutatingBinding() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID ctx1 = seedAuthorizedContext(tenant, workspace, actor, "151", "cfg-v1");
        var created = store.persistVerifiedConnection(tenant, workspace, actor,
                evidence(ctx1, "151", "cfg-v1", "66001", "77002", "org/conflict", "main"), "corr-c-1");

        UUID ctxConflict = seedAuthorizedContext(tenant, workspace, actor, "151", "cfg-v1");
        var conflict = assertThrows(RepositoryConnectionException.class,
                () -> store.persistVerifiedConnection(tenant, workspace, actor,
                        evidence(ctxConflict, "151", "cfg-v1", "66002", "77002", "org/conflict", "main"), "corr-c-2"));
        assertEquals(RepositoryConnectionError.REPOSITORY_CONNECTION_CONFLICT, conflict.getError());

        try (var conn = tenantConnection(tenant)) {
            assertEquals(created.getGithubConnectionId(), queryUuid(conn,
                    "select github_connection_id from repository.repository_connections where repository_connection_id = ?",
                    created.getRepositoryConnectionId()));
            assertEquals("AUTHORIZED", queryString(conn,
                    "select status from repository.github_authorization_contexts where context_id = ?",
                    ctxConflict));

            // Mark repository_connection DISCONNECTED and verify 409
            try (var upd = conn.prepareStatement(
                    "update repository.repository_connections set status = 'DISCONNECTED' where repository_connection_id = ?")) {
                upd.setObject(1, created.getRepositoryConnectionId());
                assertEquals(1, upd.executeUpdate());
            }
            conn.commit();
        }

        UUID ctxDisconnected = seedAuthorizedContext(tenant, workspace, actor, "151", "cfg-v1");
        var disconnected = assertThrows(RepositoryConnectionException.class,
                () -> store.persistVerifiedConnection(tenant, workspace, actor,
                        evidence(ctxDisconnected, "151", "cfg-v1", "66001", "77002", "org/conflict", "main"), "corr-c-3"));
        assertEquals(RepositoryConnectionError.REPOSITORY_CONNECTION_CONFLICT, disconnected.getError());
    }

    @Test
    void concurrentRequestsRaceSafelyWithUniqueConstraintRecovery() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        int threads = 4;
        List<UUID> contexts = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            contexts.add(seedAuthorizedContext(tenant, workspace, actor, "151", "cfg-v1"));
        }

        var ready = new CountDownLatch(threads);
        var go = new CountDownLatch(1);
        List<RepositoryConnectResult> results = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<RepositoryConnectResult>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    assertTrue(go.await(5, TimeUnit.SECONDS));
                    return store.persistVerifiedConnection(tenant, workspace, actor,
                            evidence(contexts.get(idx), "151", "cfg-v1", "99001", "99002", "org/race", "main"),
                            "corr-race-" + idx);
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            for (var future : futures) {
                results.add(future.get(10, TimeUnit.SECONDS));
            }
        }

        long createdCount = results.stream().filter(r -> r.getOutcome() == RepositoryConnectOutcome.CREATED).count();
        long reusedCount = results.stream().filter(r -> r.getOutcome() == RepositoryConnectOutcome.REUSED).count();
        assertEquals(1, createdCount);
        assertEquals(threads - 1, reusedCount);
        UUID canonicalRepoId = results.getFirst().getRepositoryConnectionId();
        assertTrue(results.stream().allMatch(r -> canonicalRepoId.equals(r.getRepositoryConnectionId())));

        try (var conn = tenantConnection(tenant)) {
            assertEquals(1L, queryLong(conn,
                    "select count(*) from repository.repository_connections where external_repo_id = '99002'"));
            assertEquals(threads, queryLong(conn,
                    "select count(*) from repository.repository_connection_audits where repository_connection_id = ?",
                    canonicalRepoId));
        }

        // Concurrent conflicting race: 2 threads with different installations for same repo
        UUID conflictWs = UUID.randomUUID();
        UUID ctxA = seedAuthorizedContext(tenant, conflictWs, actor, "151", "cfg-v1");
        UUID ctxB = seedAuthorizedContext(tenant, conflictWs, actor, "151", "cfg-v1");
        var r2 = new CountDownLatch(2);
        var g2 = new CountDownLatch(1);
        int ok = 0;
        int conflicts = 0;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var fA = pool.submit(() -> {
                r2.countDown();
                assertTrue(g2.await(5, TimeUnit.SECONDS));
                return store.persistVerifiedConnection(tenant, conflictWs, actor,
                        evidence(ctxA, "151", "cfg-v1", "99101", "99109", "org/race-conflict", "main"), "corr-rc-a");
            });
            var fB = pool.submit(() -> {
                r2.countDown();
                assertTrue(g2.await(5, TimeUnit.SECONDS));
                return store.persistVerifiedConnection(tenant, conflictWs, actor,
                        evidence(ctxB, "151", "cfg-v1", "99102", "99109", "org/race-conflict", "main"), "corr-rc-b");
            });
            assertTrue(r2.await(5, TimeUnit.SECONDS));
            g2.countDown();
            for (var future : List.of(fA, fB)) {
                try {
                    future.get(10, TimeUnit.SECONDS);
                    ok++;
                } catch (ExecutionException ex) {
                    assertInstanceOf(RepositoryConnectionException.class, ex.getCause());
                    assertEquals(RepositoryConnectionError.REPOSITORY_CONNECTION_CONFLICT,
                            ((RepositoryConnectionException) ex.getCause()).getError());
                    conflicts++;
                }
            }
        }
        assertEquals(1, ok);
        assertEquals(1, conflicts);
    }

    @Test
    void auditFailureRollsBackConnectionsAndContextConsumption() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID ctx = seedAuthorizedContext(tenant, workspace, actor, "151", "cfg-v1");

        // Blank correlationId violates audit check constraint ck_repo_conn_audits_correlation -> full rollback
        var ex = assertThrows(RepositoryConnectionException.class,
                () -> store.persistVerifiedConnection(tenant, workspace, actor,
                        evidence(ctx, "151", "cfg-v1", "44001", "44002", "org/rollback", "main"), "   "));
        assertEquals(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE, ex.getError());

        try (var conn = tenantConnection(tenant)) {
            assertEquals(0L, queryLong(conn,
                    "select count(*) from repository.github_connections where tenant_id = ?", tenant));
            assertEquals(0L, queryLong(conn,
                    "select count(*) from repository.repository_connections where tenant_id = ?", tenant));
            assertEquals(0L, queryLong(conn,
                    "select count(*) from repository.repository_connection_audits where tenant_id = ?", tenant));
            assertEquals("AUTHORIZED", queryString(conn,
                    "select status from repository.github_authorization_contexts where context_id = ?", ctx));
            assertNotNull(queryString(conn,
                    "select secret_payload from repository.github_authorization_contexts where context_id = ?", ctx));
        }
    }

    @Test
    void auditRemainsAppendOnlyAndConfigChangesPreserveBindingRevision() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID ctx = seedAuthorizedContext(tenant, workspace, actor, "151", "cfg-v1");
        var created = store.persistVerifiedConnection(tenant, workspace, actor,
                evidence(ctx, "151", "cfg-v1", "33001", "33002", "org/rev-initial", "main"), "corr-rev");

        try (var conn = tenantConnection(tenant)) {
            try (var upd = conn.prepareStatement("update repository.repository_connection_audits set outcome = 'REUSED'")) {
                assertThrows(SQLException.class, upd::executeUpdate);
            }
            conn.rollback();
        }
        try (var conn = tenantConnection(tenant)) {
            try (var del = conn.prepareStatement("delete from repository.repository_connection_audits")) {
                assertThrows(SQLException.class, del::executeUpdate);
            }
            conn.rollback();
        }
        try (var conn = tenantConnection(tenant);
             var invalidAudit = conn.prepareStatement("""
                     insert into repository.repository_connection_audits
                         (tenant_id, workspace_id, actor_identity_id, action, github_connection_id,
                          repository_connection_id, external_installation_ref, external_repo_id,
                          outcome, correlation_id, after_refs, config_revision_before, config_revision_after)
                     select tenant_id, workspace_id, actor_identity_id, 'TRACKED_BRANCH_CONFIGURE',
                            github_connection_id, repository_connection_id, external_installation_ref,
                            external_repo_id, 'UPDATED', 'invalid-audit', '[]'::jsonb, 'v1:1:1', 'v1:2:1'
                     from repository.repository_connection_audits
                     where repository_connection_id = ? limit 1
                     """)) {
            invalidAudit.setObject(1, created.getRepositoryConnectionId());
            assertThrows(SQLException.class, invalidAudit::executeUpdate);
            conn.rollback();
        }

        try (var conn = tenantConnection(tenant)) {
            long[] rev0 = revisions(conn, created.getRepositoryConnectionId());
            assertTrue(rev0[0] > 0 && rev0[1] > 0 && rev0[2] > 0);
            assertEquals(rev0[2], rev0[3]); // binding_parent_revision == github.config_revision

            try (var upd = conn.prepareStatement(
                    "update repository.repository_connections set repository_full_name = 'org/rev-renamed' where repository_connection_id = ?")) {
                upd.setObject(1, created.getRepositoryConnectionId());
                assertEquals(1, upd.executeUpdate());
            }
            long[] rev1 = revisions(conn, created.getRepositoryConnectionId());
            assertTrue(rev1[0] > rev0[0]);
            assertEquals(rev0[1], rev1[1]);

            // Restoring previous full name still creates a strictly higher revision (D06)
            try (var upd = conn.prepareStatement(
                    "update repository.repository_connections set repository_full_name = 'org/rev-initial' where repository_connection_id = ?")) {
                upd.setObject(1, created.getRepositoryConnectionId());
                assertEquals(1, upd.executeUpdate());
            }
            long[] rev2 = revisions(conn, created.getRepositoryConnectionId());
            assertTrue(rev2[0] > rev1[0]);
            assertEquals(rev1[1], rev2[1]);

            try (var insert = conn.prepareStatement("""
                    insert into repository.tracked_branches (tenant_id, repository_connection_id, ref_name)
                    values (?, ?, 'refs/heads/main')
                    """)) {
                insert.setObject(1, tenant);
                insert.setObject(2, created.getRepositoryConnectionId());
                assertEquals(1, insert.executeUpdate());
            }
            long[] branchRevision = revisions(conn, created.getRepositoryConnectionId());
            assertTrue(branchRevision[0] > rev2[0]);
            assertEquals(rev2[1], branchRevision[1]);

            // Updating parent github_connections invalidates/advances binding revision
            try (var upd = conn.prepareStatement(
                    "update repository.github_connections set credential_ref = 'rotated.pem' where github_connection_id = ?")) {
                upd.setObject(1, created.getGithubConnectionId());
                assertEquals(1, upd.executeUpdate());
            }
            long[] rev3 = revisions(conn, created.getRepositoryConnectionId());
            assertTrue(rev3[2] > rev2[2]);
            assertTrue(rev3[1] > branchRevision[1]);
            assertEquals(rev3[2], rev3[3]);
            conn.commit();
        }
    }

    @Test
    void platformPolicyDefaultsToVerificationAndAllocatesAuthoritativeRevision() throws Exception {
        long baselineRevision;
        try (var unscoped = dataSource.getConnection();
             var ps = unscoped.prepareStatement("""
                     select authority_revision, rules ->> 'prVerification',
                            rules ->> 'prAutomation', rules ->> 'commitAutomation',
                            rules ->> 'mergeAutomation'
                     from repository.trigger_policy_revisions
                     where scope_type = 'PLATFORM'
                     order by revision desc limit 1
                     """);
             var rs = ps.executeQuery()) {
            assertTrue(rs.next());
            baselineRevision = rs.getLong(1);
            assertTrue(baselineRevision > 0);
            assertEquals("MANDATORY", rs.getString(2));
            assertEquals("false", rs.getString(3));
            assertEquals("false", rs.getString(4));
            assertEquals("false", rs.getString(5));
        }

        UUID tenant = UUID.randomUUID();
        try (var conn = tenantConnection(tenant);
             var insert = conn.prepareStatement("""
                     insert into repository.trigger_policy_revisions
                         (tenant_id, scope_type, scope_ref, revision, rules)
                     values (?, 'WORKSPACE', ?, 1, '{"commitAutomation":true}'::jsonb)
                     """)) {
            insert.setObject(1, tenant);
            insert.setObject(2, UUID.randomUUID());
            assertEquals(1, insert.executeUpdate());
            assertTrue(queryLong(conn,
                    "select max(authority_revision) from repository.trigger_policy_revisions where tenant_id = ?",
                    tenant) > baselineRevision);
            conn.commit();
        }
    }

    @Autowired private TrackedBranchStore trackedStore;
    @Autowired private org.springframework.transaction.PlatformTransactionManager transactionManager;
    private TrackedBranchStore.Snapshot replaceTracked(UUID tenant,UUID id,String expected,List<String> refs,UUID actor,String correlation) {
        return new org.springframework.transaction.support.TransactionTemplate(transactionManager)
                .execute(tx->trackedStore.replace(tenant,id,expected,refs,actor,correlation));
    }
    @Test
    void replacementReadbackNoopCasRollbackAndTenantIsolation() throws Exception {
        UUID tenant=UUID.randomUUID(), workspace=UUID.randomUUID(), actor=UUID.randomUUID();
        UUID ctx=seedAuthorizedContext(tenant,workspace,actor,"151","cfg-v1");
        var created=store.persistVerifiedConnection(tenant,workspace,actor,
                evidence(ctx,"151","cfg-v1","34001","34002","org/tracked","main"),"corr-tracked");
        UUID id=created.getRepositoryConnectionId();
        var initial=trackedStore.read(tenant,id);
        assertTrue(initial.trackedBranches().isEmpty());
        var updated=replaceTracked(tenant,id,initial.configRevision(),List.of("refs/heads/Main","refs/heads/main"),actor,"corr-change");
        assertEquals(List.of("refs/heads/Main","refs/heads/main"),trackedStore.read(tenant,id).trackedBranches());
        org.junit.jupiter.api.Assertions.assertNotEquals(initial.configRevision(),updated.configRevision());
        assertEquals(initial.bindingRevision(),updated.bindingRevision());
        assertEquals(updated.configRevision(),replaceTracked(tenant,id,initial.configRevision(),updated.trackedBranches(),actor,"corr-noop").configRevision());
        assertThrows(com.livingdocs.exception.RepositoryConnectionException.class,
                ()->replaceTracked(tenant,id,initial.configRevision(),List.of(),actor,"corr-stale"));
        assertThrows(RuntimeException.class,()->replaceTracked(tenant,id,updated.configRevision(),List.of(),actor,"x".repeat(65)));
        assertEquals(updated.configRevision(),trackedStore.read(tenant,id).configRevision());
        assertEquals(updated.trackedBranches(),trackedStore.read(tenant,id).trackedBranches());
        assertThrows(com.livingdocs.exception.RepositoryConnectionException.class,()->trackedStore.read(UUID.randomUUID(),id));
        var empty=replaceTracked(tenant,id,updated.configRevision(),List.of(),actor,"corr-empty");
        assertTrue(empty.trackedBranches().isEmpty());
        try(var conn=tenantConnection(tenant)) {
            assertEquals(2,queryLong(conn,"select count(*) from repository.repository_connection_audits where repository_connection_id=? and action='TRACKED_BRANCH_CONFIGURE'",id));
        }
    }

    @Test
    void concurrentReplacementsHaveOneWinnerWithoutLostUpdates() throws Exception {
        UUID tenant=UUID.randomUUID(),workspace=UUID.randomUUID(),actor=UUID.randomUUID();
        UUID ctx=seedAuthorizedContext(tenant,workspace,actor,"151","cfg-v1");
        UUID id=store.persistVerifiedConnection(tenant,workspace,actor,
                evidence(ctx,"151","cfg-v1","35001","35002","org/concurrent","main"),"corr-concurrent").getRepositoryConnectionId();
        var before=trackedStore.read(tenant,id);
        var start=new java.util.concurrent.CountDownLatch(1);
        try(var executor=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            java.util.List<java.util.concurrent.Future<Boolean>> futures=new java.util.ArrayList<>();
            for(String branch:List.of("a","b")) futures.add(executor.submit(()->{
                start.await();
                try { replaceTracked(tenant,id,before.configRevision(),List.of("refs/heads/"+branch),actor,"corr-race");return true; }
                catch(com.livingdocs.exception.RepositoryConnectionException conflict) {
                    assertEquals(com.livingdocs.model.RepositoryConnectionError.CONFIG_CHANGED,conflict.getError());return false;
                }
            }));
            start.countDown();int winners=0;
            for(var future:futures) if(future.get(5,java.util.concurrent.TimeUnit.SECONDS)) winners++;
            assertEquals(1,winners);
        }
        assertEquals(1,trackedStore.read(tenant,id).trackedBranches().size());
    }

    private UUID seedAuthorizedContext(UUID tenant, UUID workspace, UUID actor, String appId, String cfgVersion) throws Exception {
        UUID contextId = UUID.randomUUID();
        Instant expires = Instant.now().plusSeconds(600);
        try (var conn = tenantConnection(tenant);
             var ps = conn.prepareStatement("""
                     insert into repository.github_authorization_contexts
                     (context_id, tenant_id, workspace_id, actor_identity_id, app_id, app_config_version,
                      state_digest, browser_nonce_digest, state_key_version, credential_key_version,
                      secret_payload, status, github_user_id, expires_at, token_expires_at, row_revision)
                     values (?, ?, ?, ?, ?, ?, ?, ?, 'v1', 'v1', 'sealed-ciphertext-fixture', 'AUTHORIZED', '15201', ?, ?, 2)
                     """)) {
            ps.setObject(1, contextId);
            ps.setObject(2, tenant);
            ps.setObject(3, workspace);
            ps.setObject(4, actor);
            ps.setString(5, appId);
            ps.setString(6, cfgVersion);
            ps.setString(7, "a".repeat(64));
            ps.setString(8, "b".repeat(64));
            ps.setTimestamp(9, java.sql.Timestamp.from(expires));
            ps.setTimestamp(10, java.sql.Timestamp.from(expires.plusSeconds(60)));
            assertEquals(1, ps.executeUpdate());
            conn.commit();
        }
        return contextId;
    }

    private static VerifiedRepositoryEvidence evidence(UUID contextId, String appId, String cfgVersion,
                                                       String installationId, String repoId, String fullName, String branch) {
        return new VerifiedRepositoryEvidence(contextId, 2L, appId, cfgVersion,
                Instant.now().plusSeconds(600), installationId, "fixture.pem", repoId, fullName, branch);
    }

    private java.sql.Connection tenantConnection(UUID tenant) throws SQLException {
        var conn = dataSource.getConnection();
        conn.setAutoCommit(false);
        try (var ps = conn.prepareStatement("select set_config('app.tenant_id', ?, true)")) {
            ps.setString(1, tenant.toString());
            ps.execute();
        }
        return conn;
    }

    private static long[] revisions(java.sql.Connection conn, UUID repoConnId) throws SQLException {
        try (var ps = conn.prepareStatement("""
                select r.config_revision, r.binding_revision, g.config_revision, r.binding_parent_revision
                from repository.repository_connections r
                join repository.github_connections g
                  on g.tenant_id = r.tenant_id and g.github_connection_id = r.github_connection_id
                where r.repository_connection_id = ?
                """)) {
            ps.setObject(1, repoConnId);
            try (var rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return new long[]{rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)};
            }
        }
    }

    private static long queryDirectoryCount(java.sql.Connection conn, String installationId, String repositoryId)
            throws SQLException {
        try (var ps = conn.prepareStatement("""
                select count(*) from repository.webhook_binding_directory
                where external_installation_ref = ? and external_repo_id = ?
                """)) {
            ps.setString(1, installationId);
            ps.setString(2, repositoryId);
            try (var rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getLong(1);
            }
        }
    }

    private static String queryString(java.sql.Connection conn, String sql, UUID param) throws SQLException {
        try (var ps = conn.prepareStatement(sql)) {
            ps.setObject(1, param);
            try (var rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getString(1);
            }
        }
    }

    private static UUID queryUuid(java.sql.Connection conn, String sql, UUID param) throws SQLException {
        try (var ps = conn.prepareStatement(sql)) {
            ps.setObject(1, param);
            try (var rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getObject(1, UUID.class);
            }
        }
    }

    private static long queryLong(java.sql.Connection conn, String sql, Object... params) throws SQLException {
        try (var ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (var rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getLong(1);
            }
        }
    }
}
