package com.livingdocs.identity;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

class S03IntelligenceAuthorizationMigrationTest {
    private static final String S03_PERMISSIONS_IN =
            "'ANALYSIS_READ','ANALYSIS_TRIGGER','DRIFT_READ','DRIFT_DISMISS','DRIFT_SUGGESTION_DECIDE','DRIFT_POLICY_CONFIGURE'";

    @Test
    void v18AddsS03PermissionsToExpectedWorkspaceRolesAndAuditsExistingTenants() {
        try (PostgreSQLContainer<?> db = new PostgreSQLContainer<>("postgres:17")
                .withDatabaseName("livingdocs").withUsername("postgres").withPassword("postgres")
                .withInitScript("s01-test-schema.sql")) {
            db.start();
            JdbcTemplate admin = new JdbcTemplate(new DriverManagerDataSource(db.getJdbcUrl(), "postgres", "postgres"));
            admin.execute("CREATE ROLE ld_s01_migrator LOGIN PASSWORD 'test_migrator_password'");
            admin.execute("GRANT CONNECT ON DATABASE livingdocs TO ld_s01_migrator");
            admin.execute("ALTER SCHEMA identity OWNER TO ld_s01_migrator");
            flyway(db, "17").migrate();

            UUID tenant = UUID.randomUUID();
            admin.update("INSERT INTO identity.tenants(tenant_id,name) VALUES (?,'Existing tenant')", tenant);
            Long before = admin.queryForObject(
                    "SELECT authz_revision FROM identity.tenants WHERE tenant_id=?", Long.class, tenant);
            assertThat(flyway(db, "18").migrate().migrationsExecuted).isEqualTo(1);

            assertThat(admin.queryForObject(
                    "SELECT authz_revision FROM identity.tenants WHERE tenant_id=?", Long.class, tenant))
                    .isEqualTo(before + 1);
            assertThat(admin.queryForObject(
                    "SELECT count(*) FROM identity.authorization_audit WHERE tenant_id=? AND action='CATALOG_CHANGED' AND authz_revision=?",
                    Integer.class, tenant, before + 1))
                    .isEqualTo(1);
            assertThat(admin.queryForObject(
                    "SELECT count(*) FROM identity.permission_catalog WHERE permission_code IN (" + S03_PERMISSIONS_IN + ")",
                    Integer.class)).isEqualTo(6);
            assertThat(admin.queryForObject(
                    "SELECT count(*) FROM identity.role_permissions WHERE role_code='DEVELOPER' AND permission_code IN ('ANALYSIS_READ','ANALYSIS_TRIGGER','DRIFT_READ')",
                    Integer.class)).isEqualTo(3);
            assertThat(admin.queryForObject(
                    "SELECT count(*) FROM identity.role_permissions WHERE role_code='DEVELOPER' AND permission_code IN ('DRIFT_DISMISS','DRIFT_SUGGESTION_DECIDE','DRIFT_POLICY_CONFIGURE')",
                    Integer.class)).isZero();
            assertThat(admin.queryForObject(
                    "SELECT count(*) FROM identity.role_permissions WHERE role_code='STAFF' AND permission_code IN ('ANALYSIS_READ','DRIFT_READ')",
                    Integer.class)).isEqualTo(2);
            assertThat(admin.queryForObject(
                    "SELECT count(*) FROM identity.role_permissions WHERE role_code='STAFF' AND permission_code IN ('ANALYSIS_TRIGGER','DRIFT_DISMISS','DRIFT_SUGGESTION_DECIDE','DRIFT_POLICY_CONFIGURE')",
                    Integer.class)).isZero();
            assertThat(admin.queryForObject(
                    "SELECT count(*) FROM identity.role_permissions WHERE role_code='MANAGER' AND permission_code IN ('ANALYSIS_READ','DRIFT_READ','DRIFT_DISMISS','DRIFT_SUGGESTION_DECIDE')",
                    Integer.class)).isEqualTo(4);
            assertThat(admin.queryForObject(
                    "SELECT count(*) FROM identity.role_permissions WHERE role_code='MANAGER' AND permission_code IN ('ANALYSIS_TRIGGER','DRIFT_POLICY_CONFIGURE')",
                    Integer.class)).isZero();
            assertThat(admin.queryForObject(
                    "SELECT count(*) FROM identity.role_permissions WHERE role_code='TECHNICAL_LEAD' AND permission_code IN (" + S03_PERMISSIONS_IN + ")",
                    Integer.class)).isEqualTo(6);
            assertThat(admin.queryForObject(
                    "SELECT count(*) FROM identity.role_permissions WHERE role_code IN ('TENANT_OWNER','PLATFORM_ADMIN') AND permission_code IN (" + S03_PERMISSIONS_IN + ")",
                    Integer.class)).isZero();
            assertThat(admin.queryForObject(
                    "SELECT count(*) FROM identity.flyway_schema_history WHERE success", Integer.class))
                    .isEqualTo(18);
        }
    }

    private Flyway flyway(PostgreSQLContainer<?> db, String target) {
        return Flyway.configure().dataSource(db.getJdbcUrl(), "ld_s01_migrator", "test_migrator_password")
                .schemas("identity").locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion(target)).load();
    }
}
