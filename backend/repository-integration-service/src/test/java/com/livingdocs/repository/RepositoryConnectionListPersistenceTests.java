package com.livingdocs.repository;

import static org.junit.jupiter.api.Assertions.*;

import com.livingdocs.RepositoryIntegrationServiceApplication;
import com.livingdocs.config.RepositoryConnectionListProperties;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.RepositoryConnectionAccessLevel;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryConnectionListRecord;
import com.livingdocs.model.RepositoryConnectionListResult;
import com.livingdocs.model.RepositoryConnectionStatus;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Real PostgreSQL 17 + Flyway V1-V7 + ld_s02_app RLS tests for RepositoryConnectionListStore (D03, D04, D06). */
@SpringBootTest(
        classes = RepositoryIntegrationServiceApplication.class,
        properties = "spring.config.import=")
@ActiveProfiles("db")
class RepositoryConnectionListPersistenceTests {

    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_liv153_list_db")
                    .withUsername("postgres").withPassword("test-only");

    static {
        if (DATABASE != null) {
            DATABASE.start();
            try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), "postgres", "test-only");
                 var statement = connection.createStatement()) {
                statement.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                statement.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                statement.execute("GRANT CONNECT ON DATABASE s02_liv153_list_db TO ld_s02_migrator, ld_s02_app");
                statement.execute("CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator");
                statement.execute("GRANT USAGE ON SCHEMA repository TO ld_s02_app");
            } catch (SQLException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    @Autowired
    private RepositoryConnectionListStore listStore;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private RepositoryConnectionListProperties listProperties;

    @Autowired
    private MeterRegistry meterRegistry;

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

    @AfterEach
    void restoreDefaults() {
        listProperties.setDbQueryBudget(Duration.ofMillis(2500));
    }

    @Test
    void adminSeesAllNonDeletedStatusesAndExcludesDeletedWithExactCount() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID ghId = seedGithubConnection(tenant, "153001");

        UUID activeId = seedRepoConnection(tenant, workspace, ghId, "101", "org/a-active", "main", RepositoryConnectionStatus.ACTIVE);
        UUID inactiveId = seedRepoConnection(tenant, workspace, ghId, "102", "org/b-inactive", "main", RepositoryConnectionStatus.INACTIVE);
        UUID reauthId = seedRepoConnection(tenant, workspace, ghId, "103", "org/c-reauth", "main", RepositoryConnectionStatus.REAUTHORIZATION_REQUIRED);
        UUID discId = seedRepoConnection(tenant, workspace, ghId, "104", "org/d-disc", "main", RepositoryConnectionStatus.DISCONNECTED);
        seedRepoConnection(tenant, workspace, ghId, "105", "org/e-deleted", "main", RepositoryConnectionStatus.DELETED);

        RepositoryConnectionListResult result = listStore.findPage(
                tenant, workspace, RepositoryConnectionAccessLevel.ADMIN, Set.of(), 0, 20);

        assertEquals(4L, result.getTotalElements());
        assertEquals(0, result.getPage());
        assertEquals(20, result.getSize());
        assertEquals(List.of(activeId, inactiveId, reauthId, discId),
                result.getItems().stream().map(RepositoryConnectionListRecord::getRepositoryConnectionId).toList());
        assertEquals(List.of(
                RepositoryConnectionStatus.ACTIVE,
                RepositoryConnectionStatus.INACTIVE,
                RepositoryConnectionStatus.REAUTHORIZATION_REQUIRED,
                RepositoryConnectionStatus.DISCONNECTED),
                result.getItems().stream().map(RepositoryConnectionListRecord::getStatus).toList());
    }

    @Test
    void consumerSeesOnlyActiveRowsInAuthorizedScopeAndExcludesUnknownStatuses() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID ghId = seedGithubConnection(tenant, "153002");

        UUID activeInScope = seedRepoConnection(tenant, workspace, ghId, "201", "org/a-in", "main", RepositoryConnectionStatus.ACTIVE);
        seedRepoConnection(tenant, workspace, ghId, "202", "org/b-out", "main", RepositoryConnectionStatus.ACTIVE);
        UUID inactiveInScope = seedRepoConnection(tenant, workspace, ghId, "203", "org/c-inactive", "main", RepositoryConnectionStatus.INACTIVE);
        UUID reauthInScope = seedRepoConnection(tenant, workspace, ghId, "204", "org/d-reauth", "main", RepositoryConnectionStatus.REAUTHORIZATION_REQUIRED);
        UUID discInScope = seedRepoConnection(tenant, workspace, ghId, "205", "org/e-disc", "main", RepositoryConnectionStatus.DISCONNECTED);
        UUID deletedInScope = seedRepoConnection(tenant, workspace, ghId, "206", "org/f-deleted", "main", RepositoryConnectionStatus.DELETED);
        UUID unknownInScope = seedRepoConnection(tenant, workspace, ghId, "207", "org/g-unknown", "main", "FUTURE_UNKNOWN");

        RepositoryConnectionListResult result = listStore.findPage(
                tenant,
                workspace,
                RepositoryConnectionAccessLevel.CONSUMER,
                Set.of(activeInScope, inactiveInScope, reauthInScope, discInScope, deletedInScope, unknownInScope),
                0,
                20);

        assertEquals(1L, result.getTotalElements());
        assertEquals(1, result.getItems().size());
        assertEquals(activeInScope, result.getItems().getFirst().getRepositoryConnectionId());
        assertEquals(RepositoryConnectionStatus.ACTIVE, result.getItems().getFirst().getStatus());
    }

    @Test
    void adminFailsClosedWithPersistenceUnavailableWhenUnknownStatusEncountered() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID ghId = seedGithubConnection(tenant, "153002b");

        seedRepoConnection(tenant, workspace, ghId, "211", "org/a-active", "main", RepositoryConnectionStatus.ACTIVE);
        seedRepoConnection(tenant, workspace, ghId, "212", "org/b-unknown", "main", "FUTURE_UNKNOWN");

        RepositoryConnectionException ex = assertThrows(RepositoryConnectionException.class, () -> listStore.findPage(
                tenant, workspace, RepositoryConnectionAccessLevel.ADMIN, Set.of(), 0, 20));
        assertEquals(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE, ex.getError());
    }

    @Test
    void crossTenantAndCrossWorkspaceRowsNeverLeakAndRlsEnforced() throws Exception {
        UUID tenantA = UUID.randomUUID();
        UUID tenantB = UUID.randomUUID();
        UUID ws1 = UUID.randomUUID();
        UUID ws2 = UUID.randomUUID();
        UUID ghA = seedGithubConnection(tenantA, "153003");
        UUID ghB = seedGithubConnection(tenantB, "153004");

        UUID repoA1 = seedRepoConnection(tenantA, ws1, ghA, "301", "org/a1", "main", RepositoryConnectionStatus.ACTIVE);
        seedRepoConnection(tenantA, ws2, ghA, "302", "org/a2", "main", RepositoryConnectionStatus.ACTIVE);
        UUID repoB1 = seedRepoConnection(tenantB, ws1, ghB, "301", "org/b1", "main", RepositoryConnectionStatus.ACTIVE);

        var adminA = listStore.findPage(tenantA, ws1, RepositoryConnectionAccessLevel.ADMIN, Set.of(), 0, 20);
        assertEquals(1L, adminA.getTotalElements());
        assertEquals(List.of(repoA1), adminA.getItems().stream().map(RepositoryConnectionListRecord::getRepositoryConnectionId).toList());

        var consumerCrossTenant = listStore.findPage(
                tenantB, ws1, RepositoryConnectionAccessLevel.CONSUMER, Set.of(repoA1, repoB1), 0, 20);
        assertEquals(1L, consumerCrossTenant.getTotalElements());
        assertEquals(List.of(repoB1),
                consumerCrossTenant.getItems().stream().map(RepositoryConnectionListRecord::getRepositoryConnectionId).toList());

        try (var unscoped = dataSource.getConnection();
             var ps = unscoped.prepareStatement("select count(*) from repository.repository_connections");
             var rs = ps.executeQuery()) {
            assertTrue(rs.next());
            assertEquals(0L, rs.getLong(1));
        }
    }

    @Test
    void fixedSortUsesFullNameAscNullsLastThenConnectionIdAscAcrossPagesAndOutOfRangePage() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID ghId = seedGithubConnection(tenant, "153005");

        UUID dup1 = UUID.fromString("00000000-0000-4000-8000-000000000010");
        UUID dup2 = UUID.fromString("00000000-0000-4000-8000-000000000020");
        UUID beta = UUID.fromString("00000000-0000-4000-8000-000000000005");
        UUID null1 = UUID.fromString("00000000-0000-4000-8000-000000000001");
        UUID null2 = UUID.fromString("00000000-0000-4000-8000-000000000002");

        seedRepoConnectionWithId(dup2, tenant, workspace, ghId, "401", "org/alpha", "main", RepositoryConnectionStatus.ACTIVE);
        seedRepoConnectionWithId(null2, tenant, workspace, ghId, "402", null, null, RepositoryConnectionStatus.INACTIVE);
        seedRepoConnectionWithId(beta, tenant, workspace, ghId, "403", "org/beta", "develop", RepositoryConnectionStatus.ACTIVE);
        seedRepoConnectionWithId(dup1, tenant, workspace, ghId, "404", "org/alpha", "main", RepositoryConnectionStatus.ACTIVE);
        seedRepoConnectionWithId(null1, tenant, workspace, ghId, "405", null, null, RepositoryConnectionStatus.ACTIVE);

        var p0 = listStore.findPage(tenant, workspace, RepositoryConnectionAccessLevel.ADMIN, Set.of(), 0, 2);
        var p1 = listStore.findPage(tenant, workspace, RepositoryConnectionAccessLevel.ADMIN, Set.of(), 1, 2);
        var p2 = listStore.findPage(tenant, workspace, RepositoryConnectionAccessLevel.ADMIN, Set.of(), 2, 2);
        var outOfRange = listStore.findPage(tenant, workspace, RepositoryConnectionAccessLevel.ADMIN, Set.of(), 5, 2);

        assertEquals(5L, p0.getTotalElements());
        assertEquals(List.of(dup1, dup2), p0.getItems().stream().map(RepositoryConnectionListRecord::getRepositoryConnectionId).toList());
        assertEquals(List.of(beta, null1), p1.getItems().stream().map(RepositoryConnectionListRecord::getRepositoryConnectionId).toList());
        assertEquals(List.of(null2), p2.getItems().stream().map(RepositoryConnectionListRecord::getRepositoryConnectionId).toList());

        assertEquals(5L, outOfRange.getTotalElements());
        assertTrue(outOfRange.getItems().isEmpty());
    }

    @Test
    void listingIsStrictlyReadOnlyAcrossAllTables() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID ghId = seedGithubConnection(tenant, "153006");
        UUID repoId = seedRepoConnection(tenant, workspace, ghId, "501", "org/readonly", "main", RepositoryConnectionStatus.ACTIVE);

        String beforeUpdatedAt;
        long auditsBefore;
        try (var conn = tenantConnection(tenant)) {
            beforeUpdatedAt = queryString(conn,
                    "select updated_at::text from repository.repository_connections where repository_connection_id = ?", repoId);
            auditsBefore = queryLong(conn,
                    "select count(*) from repository.repository_connection_audits where workspace_id = ?", workspace);
        }

        listStore.findPage(tenant, workspace, RepositoryConnectionAccessLevel.ADMIN, Set.of(), 0, 20);
        listStore.findPage(tenant, workspace, RepositoryConnectionAccessLevel.CONSUMER, Set.of(repoId), 0, 20);

        try (var conn = tenantConnection(tenant)) {
            assertEquals(beforeUpdatedAt, queryString(conn,
                    "select updated_at::text from repository.repository_connections where repository_connection_id = ?", repoId));
            assertEquals(auditsBefore, queryLong(conn,
                    "select count(*) from repository.repository_connection_audits where workspace_id = ?", workspace));
            assertEquals(1L, queryLong(conn,
                    "select count(*) from repository.repository_connections where workspace_id = ?", workspace));
        }
    }

    @Test
    void statementTimeoutEnforcedByPostgresReturns503AndIncrementsTimeoutMetric() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID ghId = seedGithubConnection(tenant, "153007");
        seedRepoConnection(tenant, workspace, ghId, "601", "org/timeout", "main", RepositoryConnectionStatus.ACTIVE);

        double beforeTimeouts = meterRegistry.counter("api048.db.timeouts", "actor_kind", "ADMIN").count();
        listProperties.setDbQueryBudget(Duration.ofMillis(200));

        try (var lockConn = tenantConnection(tenant);
             var lockStmt = lockConn.createStatement()) {
            lockStmt.execute("LOCK TABLE repository.repository_connections IN ACCESS EXCLUSIVE MODE");

            var ex = assertThrows(RepositoryConnectionException.class,
                    () -> listStore.findPage(tenant, workspace, RepositoryConnectionAccessLevel.ADMIN, Set.of(), 0, 20));
            assertEquals(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE, ex.getError());
            lockConn.rollback();
        }

        double afterTimeouts = meterRegistry.counter("api048.db.timeouts", "actor_kind", "ADMIN").count();
        assertTrue(afterTimeouts >= beforeTimeouts + 1.0);
    }

    @Test
    void concurrentMultiTenantReadsRemainIsolatedUnderVirtualThreads() throws Exception {
        UUID tenantA = UUID.randomUUID();
        UUID tenantB = UUID.randomUUID();
        UUID ws = UUID.randomUUID();
        UUID ghA = seedGithubConnection(tenantA, "153008");
        UUID ghB = seedGithubConnection(tenantB, "153009");
        UUID repoA = seedRepoConnection(tenantA, ws, ghA, "701", "org/conc-a", "main", RepositoryConnectionStatus.ACTIVE);
        UUID repoB = seedRepoConnection(tenantB, ws, ghB, "702", "org/conc-b", "main", RepositoryConnectionStatus.ACTIVE);

        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<UUID>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                boolean useA = (i % 2 == 0);
                futures.add(pool.submit(() -> {
                    var res = listStore.findPage(
                            useA ? tenantA : tenantB, ws, RepositoryConnectionAccessLevel.ADMIN, Set.of(), 0, 20);
                    assertEquals(1L, res.getTotalElements());
                    return res.getItems().getFirst().getRepositoryConnectionId();
                }));
            }
            for (int i = 0; i < 8; i++) {
                UUID expected = (i % 2 == 0) ? repoA : repoB;
                assertEquals(expected, futures.get(i).get(10, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void explainAnalyzeBuffersCaptureForAdminAndConsumerQueries() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID ghId = seedGithubConnection(tenant, "153010");
        List<UUID> seededIds = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            seededIds.add(seedRepoConnection(
                    tenant, workspace, ghId, String.valueOf(8000 + i),
                    "org/repo-" + String.format("%02d", i), "main", RepositoryConnectionStatus.ACTIVE));
        }

        try (var conn = tenantConnection(tenant)) {
            List<String> adminPlan = explain(conn, """
                    EXPLAIN (ANALYZE, BUFFERS)
                    select r.* from repository.repository_connections r
                    where r.tenant_id = ? and r.workspace_id = ? and r.status <> 'DELETED'
                    order by r.repository_full_name asc nulls last, r.repository_connection_id asc
                    limit 20 offset 0
                    """, ps -> {
                ps.setObject(1, tenant);
                ps.setObject(2, workspace);
            });
            assertFalse(adminPlan.isEmpty());
            System.out.println("=== API-048 EXPLAIN ADMIN PAGE ===");
            adminPlan.forEach(System.out::println);

            List<UUID> scopeIds = seededIds.subList(0, 10);
            List<String> consumerPlan = explain(conn, """
                    EXPLAIN (ANALYZE, BUFFERS)
                    select r.* from repository.repository_connections r
                    where r.tenant_id = ? and r.workspace_id = ? and r.status = 'ACTIVE'
                      and r.repository_connection_id in (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    order by r.repository_full_name asc nulls last, r.repository_connection_id asc
                    limit 20 offset 0
                    """, ps -> {
                ps.setObject(1, tenant);
                ps.setObject(2, workspace);
                for (int i = 0; i < scopeIds.size(); i++) {
                    ps.setObject(3 + i, scopeIds.get(i));
                }
            });
            assertFalse(consumerPlan.isEmpty());
            System.out.println("=== API-048 EXPLAIN CONSUMER PAGE ===");
            consumerPlan.forEach(System.out::println);
        }
    }

    private UUID seedGithubConnection(UUID tenant, String installRef) throws SQLException {
        UUID id = UUID.randomUUID();
        try (var conn = tenantConnection(tenant);
             var ps = conn.prepareStatement("""
                     insert into repository.github_connections
                     (github_connection_id, tenant_id, external_installation_ref, credential_ref, status)
                     values (?, ?, ?, 'fixture.pem', 'CONNECTED')
                     """)) {
            ps.setObject(1, id);
            ps.setObject(2, tenant);
            ps.setString(3, installRef);
            assertEquals(1, ps.executeUpdate());
            conn.commit();
        }
        return id;
    }

    private UUID seedRepoConnection(UUID tenant, UUID workspace, UUID githubConnId, String externalRepoId,
                                    String fullName, String defaultBranch, String status) throws SQLException {
        UUID id = UUID.randomUUID();
        seedRepoConnectionWithId(id, tenant, workspace, githubConnId, externalRepoId, fullName, defaultBranch, status);
        return id;
    }

    private void seedRepoConnectionWithId(UUID id, UUID tenant, UUID workspace, UUID githubConnId,
                                          String externalRepoId, String fullName, String defaultBranch,
                                          String status) throws SQLException {
        try (var conn = tenantConnection(tenant);
             var ps = conn.prepareStatement("""
                     insert into repository.repository_connections
                     (repository_connection_id, tenant_id, workspace_id, github_connection_id,
                      external_repo_id, repository_full_name, default_branch, status)
                     values (?, ?, ?, ?, ?, ?, ?, ?)
                     """)) {
            ps.setObject(1, id);
            ps.setObject(2, tenant);
            ps.setObject(3, workspace);
            ps.setObject(4, githubConnId);
            ps.setString(5, externalRepoId);
            ps.setString(6, fullName);
            ps.setString(7, defaultBranch);
            ps.setString(8, status);
            assertEquals(1, ps.executeUpdate());
            conn.commit();
        }
    }

    private Connection tenantConnection(UUID tenant) throws SQLException {
        var conn = dataSource.getConnection();
        conn.setAutoCommit(false);
        try (var ps = conn.prepareStatement("select set_config('app.tenant_id', ?, true)")) {
            ps.setString(1, tenant.toString());
            ps.execute();
        }
        return conn;
    }

    @FunctionalInterface
    private interface Binder {
        void bind(java.sql.PreparedStatement ps) throws SQLException;
    }

    private static List<String> explain(Connection conn, String sql, Binder binder) throws SQLException {
        List<String> lines = new ArrayList<>();
        try (var ps = conn.prepareStatement(sql)) {
            binder.bind(ps);
            try (var rs = ps.executeQuery()) {
                while (rs.next()) {
                    lines.add(rs.getString(1));
                }
            }
        }
        return lines;
    }

    private static String queryString(Connection conn, String sql, UUID param) throws SQLException {
        try (var ps = conn.prepareStatement(sql)) {
            ps.setObject(1, param);
            try (var rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getString(1);
            }
        }
    }

    private static long queryLong(Connection conn, String sql, Object... params) throws SQLException {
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
