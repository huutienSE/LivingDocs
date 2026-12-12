package com.livingdocs.repository;

import static org.junit.jupiter.api.Assertions.*;

import com.livingdocs.RepositoryIntegrationServiceApplication;
import com.livingdocs.model.RepositoryConnectionDetailRecord;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Real PostgreSQL 17 + Flyway V14 + ld_s02_app RLS tests for RepositoryConnectionDetailStore (API-049). */
@SpringBootTest(
        classes = RepositoryIntegrationServiceApplication.class,
        properties = "spring.config.import=")
@ActiveProfiles("db")
class RepositoryConnectionDetailPersistenceTests {

    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_liv154_db")
                    .withUsername("postgres").withPassword("test-only");

    static {
        if (DATABASE != null) {
            DATABASE.start();
            try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), "postgres", "test-only");
                 var statement = connection.createStatement()) {
                statement.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                statement.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                statement.execute("GRANT CONNECT ON DATABASE s02_liv154_db TO ld_s02_migrator, ld_s02_app");
                statement.execute("CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator");
                statement.execute("GRANT USAGE ON SCHEMA repository TO ld_s02_app");
            } catch (SQLException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    @Autowired
    private RepositoryConnectionDetailStore detailStore;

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
    void readsTenantScopedDetailsExcludesDeletedAndRemainsReadOnly() throws Exception {
        UUID tenantA = UUID.randomUUID();
        UUID tenantB = UUID.randomUUID();
        UUID wsCore = UUID.randomUUID();

        UUID ghId = seedGithub(tenantA, "9001");
        UUID activeId = seedRepo(tenantA, wsCore, ghId, "987654", "acme/payments-v2", "ACTIVE");
        UUID deletedId = seedRepo(tenantA, wsCore, ghId, "987655", "acme/deleted-repo", "DELETED");

        Optional<RepositoryConnectionDetailRecord> found = detailStore.findById(tenantA, activeId);
        assertTrue(found.isPresent());
        assertEquals("987654", found.get().getExternalRepoId());
        assertEquals("acme/payments-v2", found.get().getRepositoryFullName());
        assertEquals("ACTIVE", found.get().getStatus());
        assertTrue(found.get().getConfigRevision().startsWith("v1:"));

        // Repeat read returns identical configRevision and writes zero audit rows
        Optional<RepositoryConnectionDetailRecord> second = detailStore.findById(tenantA, activeId);
        assertTrue(second.isPresent());
        assertEquals(found.get().getConfigRevision(), second.get().getConfigRevision());
        assertEquals(0, countAudits(tenantA, activeId));

        // Cross-tenant RLS isolation and DELETED exclusion
        assertTrue(detailStore.findById(tenantB, activeId).isEmpty());
        assertTrue(detailStore.findById(tenantA, deletedId).isEmpty());
    }

    private UUID seedGithub(UUID tenantId, String installationRef) throws SQLException {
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
                    VALUES (?, ?, ?, 'github-app://secret/9001', 'CONNECTED', NOW())
                    """)) {
                ins.setObject(1, id);
                ins.setObject(2, tenantId);
                ins.setString(3, installationRef);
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

    private int countAudits(UUID tenantId, UUID repoId) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (var ps = c.prepareStatement("SELECT set_config('app.tenant_id', ?, true)")) {
                ps.setString(1, tenantId.toString());
                ps.execute();
            }
            try (var q = c.prepareStatement("""
                    SELECT count(*) FROM repository.repository_connection_audits
                    WHERE tenant_id = ? AND repository_connection_id = ?
                    """)) {
                q.setObject(1, tenantId);
                q.setObject(2, repoId);
                try (var rs = q.executeQuery()) {
                    rs.next();
                    int count = rs.getInt(1);
                    c.commit();
                    return count;
                }
            }
        }
    }
}
