package com.livingdocs.identity;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AdminMigrationUpgradeTest {
    @Test void v13RepairsBothMembershipLifecyclesUnderTheMigratorRole() throws Exception {
        try (PostgreSQLContainer<?> db = new PostgreSQLContainer<>("postgres:17")
                .withDatabaseName("livingdocs").withUsername("postgres").withPassword("postgres")
                .withInitScript("s01-test-schema.sql")) {
            db.start();
            JdbcTemplate admin = new JdbcTemplate(new DriverManagerDataSource(db.getJdbcUrl(), "postgres", "postgres"));
            admin.execute("CREATE ROLE ld_s01_migrator LOGIN PASSWORD 'test_migrator_password'");
            admin.execute("GRANT CONNECT ON DATABASE livingdocs TO ld_s01_migrator");
            admin.execute("ALTER SCHEMA identity OWNER TO ld_s01_migrator");
            flyway(db, "12").migrate();

            UUID tenant = UUID.randomUUID(), workspace = UUID.randomUUID();
            admin.update("INSERT INTO identity.tenants(tenant_id,name) VALUES (?,'Upgrade')", tenant);
            admin.update("INSERT INTO identity.workspaces(tenant_id,workspace_id,name) VALUES (?,?,'Upgrade')",
                    tenant, workspace);
            UUID[] workspaceMembers = new UUID[3];
            UUID[] grants = new UUID[3];
            for (int i = 0; i < 3; i++) {
                UUID identity = UUID.randomUUID(), parent = UUID.randomUUID(), child = UUID.randomUUID();
                workspaceMembers[i] = child;
                grants[i] = UUID.randomUUID();
                admin.update("INSERT INTO identity.identities(identity_id,email,status) VALUES (?,?,'ACTIVE')",
                        identity, "v13-" + i + "@example.test");
                admin.update("INSERT INTO identity.tenant_memberships(membership_id,tenant_id,identity_id) VALUES (?,?,?)",
                        parent, tenant, identity);
                admin.update("""
                        INSERT INTO identity.workspace_memberships(
                            workspace_membership_id,tenant_id,workspace_id,tenant_membership_id,identity_id)
                        VALUES (?,?,?,?,?)
                        """, child, tenant, workspace, parent, identity);
                admin.update("""
                        INSERT INTO identity.workspace_role_assignments(tenant_id,workspace_id,workspace_membership_id,role_code)
                        VALUES (?,?,?,'DEVELOPER')
                        """, tenant, workspace, child);
                admin.update("""
                        INSERT INTO identity.repository_grants(grant_id,tenant_id,workspace_id,workspace_membership_id,
                            repository_connection_id,provenance,operator_identity_id,verification_status,
                            verification_source,verified_at,verified_binding_revision)
                        VALUES (?,?,?,?,?, 'Original grant provenance', ?, 'VERIFIED','S02',CURRENT_TIMESTAMP,7)
                        """, grants[i], tenant, workspace, child, UUID.randomUUID(), identity);
                if (i == 0) {
                    admin.update("""
                            INSERT INTO identity.tenant_role_assignments(tenant_id,tenant_membership_id,role_code)
                            VALUES (?,?,'TENANT_OWNER')
                            """, tenant, parent);
                    admin.update("UPDATE identity.tenant_memberships SET status='REVOKED',ended_at=now() WHERE membership_id=?",
                            parent);
                } else if (i == 1) {
                    admin.update("""
                            UPDATE identity.workspace_memberships SET status='REVOKED',ended_at=now()
                            WHERE workspace_membership_id=?
                            """, child);
                }
            }
            long before = admin.queryForObject("SELECT authz_revision FROM identity.tenants WHERE tenant_id=?",
                    Long.class, tenant);

            assertThat(flyway(db, "13").migrate().migrationsExecuted).isEqualTo(1);
            for (int i = 0; i < 3; i++) {
                String expected = i < 2 ? "REVOKED" : "ACTIVE";
                assertThat(admin.queryForObject("""
                        SELECT status FROM identity.workspace_memberships WHERE workspace_membership_id=?
                        """, String.class, workspaceMembers[i])).isEqualTo(expected);
                assertThat(admin.queryForObject("""
                        SELECT status FROM identity.workspace_role_assignments WHERE workspace_membership_id=?
                        """, String.class, workspaceMembers[i])).isEqualTo(expected);
                assertThat(admin.queryForObject("""
                        SELECT status || ':' || verification_status || ':' || verified_binding_revision || ':' || provenance
                        FROM identity.repository_grants WHERE grant_id=?
                        """, String.class, grants[i])).isEqualTo(expected + ":VERIFIED:7:Original grant provenance");
            }
            assertThat(admin.queryForObject("SELECT status FROM identity.tenant_role_assignments WHERE tenant_id=?",
                    String.class, tenant)).isEqualTo("REVOKED");
            assertThat(admin.queryForObject("""
                    SELECT role_set_version FROM identity.workspace_memberships WHERE workspace_membership_id=?
                    """, Long.class, workspaceMembers[0])).isEqualTo(2L);
            assertThat(admin.queryForObject("""
                    SELECT count(*) FROM identity.authorization_audit
                    WHERE tenant_id=? AND authz_revision>? AND actor_identity_id IS NULL
                      AND actor_kind='DBA' AND db_actor_name='ld_s01_migrator'
                      AND reason LIKE 'LIV-189 V13 system data repair:%'
                    """, Integer.class, tenant, before)).isEqualTo(8);
            assertThat(admin.queryForObject("""
                    SELECT authz_revision FROM identity.tenants WHERE tenant_id=?
                    """, Long.class, tenant)).isEqualTo(before + 8);

            try (Connection app = DriverManager.getConnection(db.getJdbcUrl(), "ld_s01_app", "test_app_password");
                    Statement sql = app.createStatement()) {
                app.setAutoCommit(false);
                sql.execute("SET LOCAL ROLE ld_s01_http_writer");
                assertThat(sql.executeUpdate("UPDATE identity.tenant_role_assignments SET row_version=row_version+1"))
                        .isZero(); // RLS denies writes without transaction tenant context.
                assertThatThrownBy(() -> sql.executeUpdate("UPDATE identity.tenant_role_assignments SET role_code='TENANT_OWNER'"))
                        .isInstanceOf(java.sql.SQLException.class);
                app.rollback();
            }
        }
    }

    @Test void v7ToV8ToV9PreservesAuthorityAndNarrowsRecipientReads() throws Exception {
        try (PostgreSQLContainer<?> db = new PostgreSQLContainer<>("postgres:17")
                .withDatabaseName("livingdocs").withUsername("postgres").withPassword("postgres")
                .withInitScript("s01-test-schema.sql")) {
            db.start();
            JdbcTemplate admin = new JdbcTemplate(new DriverManagerDataSource(db.getJdbcUrl(), "postgres", "postgres"));
            admin.execute("CREATE ROLE ld_s01_migrator LOGIN PASSWORD 'test_migrator_password'");
            admin.execute("GRANT CONNECT ON DATABASE livingdocs TO ld_s01_migrator");
            admin.execute("ALTER SCHEMA identity OWNER TO ld_s01_migrator");
            flyway(db, "7").migrate();
            UUID tenant = UUID.randomUUID(), recipient = UUID.randomUUID(), stranger = UUID.randomUUID();
            admin.update("INSERT INTO identity.tenants(tenant_id,name) VALUES (?,'Existing tenant')", tenant);
            admin.update("INSERT INTO identity.identities(identity_id,email,status) VALUES (?,?,'ACTIVE')",
                    recipient, "recipient@example.com");
            admin.update("INSERT INTO identity.identities(identity_id,email,status) VALUES (?,?,'ACTIVE')",
                    stranger, "stranger@example.com");
            Long revision = admin.queryForObject(
                    "SELECT authz_revision FROM identity.tenants WHERE tenant_id=?", Long.class, tenant);

            flyway(db, "8").migrate();
            assertThat(admin.queryForObject("SELECT authz_revision FROM identity.tenants WHERE tenant_id=?",
                    Long.class, tenant)).isEqualTo(revision);
            assertThat(admin.queryForObject("SELECT count(*) FROM identity.flyway_schema_history WHERE success",
                    Integer.class)).isEqualTo(8);
            // Guard the checksum already applied to persisted PR4 databases.
            assertThat(admin.queryForObject("SELECT checksum FROM identity.flyway_schema_history WHERE version='8'",
                    Integer.class)).isEqualTo(1987822391);
            assertThat(admin.queryForObject("""
                    SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
                    WHERE n.nspname='identity' AND c.relkind='r' AND c.relrowsecurity
                    """, Integer.class)).isEqualTo(14);
            assertThat(admin.queryForObject("SELECT has_table_privilege('ld_s01_app',"
                    + "'identity.tenant_memberships','INSERT')", Boolean.class)).isFalse();
            assertThat(admin.queryForObject("SELECT has_table_privilege('ld_s01_http_writer',"
                    + "'identity.tenant_memberships','INSERT')", Boolean.class)).isTrue();
            assertThat(admin.queryForObject("SELECT has_table_privilege('ld_s01_http_writer',"
                    + "'identity.tenants','UPDATE')", Boolean.class)).isFalse();
            assertThat(admin.queryForObject("SELECT to_regprocedure('identity.bump_workspace_role_set_version()') IS NULL",
                    Boolean.class)).isTrue();

            UUID invitation = UUID.randomUUID();
            admin.update("""
                    INSERT INTO identity.tenant_invitations(
                        invitation_id,tenant_id,recipient_email_normalized,recipient_identity_id,
                        invited_by_identity_id,expires_at)
                    VALUES (?,?,?,?,?,now() + interval '7 days')
                    """, invitation, tenant, "recipient@example.com", recipient, stranger);
            try (Connection app = DriverManager.getConnection(db.getJdbcUrl(), "ld_s01_app",
                    "test_app_password")) {
                app.setAutoCommit(false);
                try (Statement sql = app.createStatement()) {
                    sql.execute("SELECT set_config('app.tenant_id','" + tenant + "',true)");
                    sql.execute("SELECT set_config('app.identity_id','" + stranger + "',true)");
                    assertThat(count(sql)).isZero();
                    sql.execute("SELECT set_config('app.identity_id','" + recipient + "',true)");
                    assertThat(count(sql)).isEqualTo(1);
                }
                app.rollback();
            }
            UUID otherTenant = UUID.randomUUID(), forged = UUID.randomUUID();
            admin.update("INSERT INTO identity.tenants(tenant_id,name) VALUES (?,'Other')", otherTenant);
            try (Connection app = DriverManager.getConnection(db.getJdbcUrl(), "ld_s01_app",
                    "test_app_password")) {
                app.setAutoCommit(false);
                try (Statement sql = app.createStatement()) {
                    sql.execute("SELECT set_config('app.tenant_id','" + tenant + "',true)");
                    sql.execute("SELECT set_config('app.identity_id','" + stranger + "',true)");
                    sql.execute("SELECT set_config('app.actor_identity_id','" + stranger + "',true)");
                    sql.execute("SELECT set_config('app.actor_kind','USER',true)");
                    sql.execute("SELECT set_config('app.actor_ref','" + stranger + "',true)");
                    sql.execute("SET LOCAL ROLE ld_s01_http_writer");
                    assertThatThrownBy(() -> sql.execute("""
                            INSERT INTO identity.tenant_invitations(
                                invitation_id,tenant_id,recipient_email_normalized,
                                recipient_identity_id,invited_by_identity_id,expires_at)
                            VALUES ('%s','%s','recipient@example.com','%s','%s',now()+interval '7 days')
                            """.formatted(forged, otherTenant, recipient, stranger)))
                            .hasMessageContaining("row-level security");
                }
                app.rollback();
            }
            assertThat(admin.queryForObject("SELECT count(*) FROM identity.tenant_invitations WHERE invitation_id=?",
                    Integer.class, forged)).isZero();
            UUID tenantMember = UUID.randomUUID(), workspace = UUID.randomUUID(), workspaceMember = UUID.randomUUID();
            admin.update("INSERT INTO identity.tenant_memberships(membership_id,tenant_id,identity_id) VALUES (?,?,?)",
                    tenantMember, tenant, recipient);
            admin.update("INSERT INTO identity.workspaces(workspace_id,tenant_id,name) VALUES (?,?,'Upgrade workspace')",
                    workspace, tenant);
            admin.update("""
                    INSERT INTO identity.workspace_memberships(
                        workspace_membership_id,tenant_id,workspace_id,tenant_membership_id,identity_id)
                    VALUES (?,?,?,?,?)
                    """, workspaceMember, tenant, workspace, tenantMember, recipient);
            admin.update("""
                    INSERT INTO identity.workspace_role_assignments(
                        tenant_id,workspace_id,workspace_membership_id,role_code)
                    VALUES (?,?,?,'DEVELOPER')
                    """, tenant, workspace, workspaceMember);
            Long beforeV9 = admin.queryForObject("SELECT authz_revision FROM identity.tenants WHERE tenant_id=?",
                    Long.class, tenant);
            flyway(db, "9").migrate();
            assertThat(admin.queryForObject("SELECT count(*) FROM identity.flyway_schema_history WHERE success",
                    Integer.class)).isEqualTo(9);
            assertThat(admin.queryForObject("SELECT authz_revision FROM identity.tenants WHERE tenant_id=?",
                    Long.class, tenant)).isEqualTo(beforeV9);
            assertThat(admin.queryForObject("""
                    SELECT prosecdef FROM pg_proc
                    WHERE oid='identity.bump_workspace_role_set_version()'::regprocedure
                    """, Boolean.class)).isFalse();
            assertThat(admin.queryForObject("""
                    SELECT count(*) FROM pg_trigger
                    WHERE tgrelid='identity.workspace_role_assignments'::regclass
                      AND tgname='bump_workspace_role_set_version' AND NOT tgisinternal
                    """, Integer.class)).isEqualTo(1);
            assertThat(admin.queryForObject("SELECT role_set_version FROM identity.workspace_memberships WHERE workspace_membership_id=?",
                    Long.class, workspaceMember)).isZero();
            admin.update("""
                    UPDATE identity.workspace_role_assignments SET status='REVOKED', ended_at=now()
                    WHERE workspace_membership_id=? AND role_code='DEVELOPER'
                    """, workspaceMember);
            assertThat(admin.queryForObject("SELECT role_set_version FROM identity.workspace_memberships WHERE workspace_membership_id=?",
                    Long.class, workspaceMember)).isEqualTo(1L);
            flyway(db, "9").migrate();
            assertThat(admin.queryForObject("SELECT count(*) FROM identity.tenant_invitations",
                    Integer.class)).isEqualTo(1);
            flyway(db, "10").migrate();
            assertThat(admin.queryForObject("SELECT count(*) FROM identity.flyway_schema_history WHERE success",
                    Integer.class)).isEqualTo(10);
            UUID ownerActor = UUID.randomUUID(), ownerMember = UUID.randomUUID();
            admin.update("INSERT INTO identity.identities(identity_id,email,status) VALUES (?,?,'ACTIVE')",
                    ownerActor, "upgrade-owner@example.com");
            admin.update("INSERT INTO identity.tenant_memberships(membership_id,tenant_id,identity_id) VALUES (?,?,?)",
                    ownerMember, tenant, ownerActor);
            admin.update("INSERT INTO identity.tenant_role_assignments(tenant_id,tenant_membership_id,role_code) VALUES (?,?,'TENANT_OWNER')",
                    tenant, ownerMember);
            try (Connection app = DriverManager.getConnection(db.getJdbcUrl(), "ld_s01_app",
                    "test_app_password")) {
                app.setAutoCommit(false);
                try (Statement sql = app.createStatement()) {
                    sql.execute("SELECT set_config('app.tenant_id','" + tenant + "',true)");
                    sql.execute("SELECT set_config('app.identity_id','" + stranger + "',true)");
                    assertThat(count(sql)).isZero();
                    sql.execute("SELECT set_config('app.identity_id','" + ownerActor + "',true)");
                    assertThat(count(sql)).isEqualTo(1);
                    sql.execute("SELECT set_config('app.tenant_id','" + otherTenant + "',true)");
                    assertThat(count(sql)).isZero();
                }
                app.rollback();
            }
        }
    }

    @Test void freshInstallHttpAuditWorksBeforeOptionalCliRoleBootstrap() throws Exception {
        try (PostgreSQLContainer<?> db = new PostgreSQLContainer<>("postgres:17")
                .withDatabaseName("livingdocs").withUsername("postgres").withPassword("postgres")) {
            db.start();
            JdbcTemplate admin = new JdbcTemplate(new DriverManagerDataSource(db.getJdbcUrl(), "postgres", "postgres"));
            admin.execute("CREATE ROLE ld_s01_migrator LOGIN PASSWORD 'test_migrator_password'");
            admin.execute("CREATE ROLE ld_s01_app LOGIN PASSWORD 'test_app_password'");
            admin.execute("CREATE ROLE ld_s01_http_writer NOLOGIN NOBYPASSRLS");
            admin.execute("GRANT ld_s01_http_writer TO ld_s01_app WITH INHERIT FALSE, SET TRUE, ADMIN FALSE");
            admin.execute("GRANT CONNECT ON DATABASE livingdocs TO ld_s01_migrator, ld_s01_app");
            admin.execute("CREATE SCHEMA identity AUTHORIZATION ld_s01_migrator");
            admin.execute("GRANT USAGE ON SCHEMA identity TO ld_s01_app");
            assertThat(flyway(db, "13").migrate().migrationsExecuted).isEqualTo(13);
            assertThat(admin.queryForObject("SELECT count(*) FROM pg_roles WHERE rolname='ld_s01_provisioner'",
                    Integer.class)).isZero();

            UUID tenant = UUID.randomUUID(), actor = UUID.randomUUID(), invitation = UUID.randomUUID();
            admin.update("INSERT INTO identity.tenants(tenant_id,name) VALUES (?,'Fresh installation')", tenant);
            admin.update("INSERT INTO identity.identities(identity_id,email,status) VALUES (?,?,'ACTIVE')",
                    actor, "fresh-owner@example.test");
            Long beforeInvitation = admin.queryForObject(
                    "SELECT authz_revision FROM identity.tenants WHERE tenant_id=?", Long.class, tenant);
            try (Connection app = DriverManager.getConnection(db.getJdbcUrl(), "ld_s01_app",
                    "test_app_password")) {
                app.setAutoCommit(false);
                try (Statement sql = app.createStatement()) {
                    sql.execute("SELECT set_config('app.tenant_id','" + tenant + "',true)");
                    sql.execute("SELECT set_config('app.identity_id','" + actor + "',true)");
                    sql.execute("SELECT set_config('app.actor_identity_id','" + actor + "',true)");
                    sql.execute("SELECT set_config('app.actor_kind','USER',true)");
                    sql.execute("SELECT set_config('app.actor_ref','" + actor + "',true)");
                    sql.execute("SELECT set_config('app.change_reason','Fresh HTTP audit regression',true)");
                    sql.execute("SET LOCAL ROLE ld_s01_http_writer");
                    sql.execute("""
                            INSERT INTO identity.tenant_invitations(
                                invitation_id,tenant_id,recipient_email_normalized,
                                recipient_identity_id,invited_by_identity_id,expires_at)
                            VALUES ('%s','%s','fresh-recipient@example.test',NULL,'%s',now()+interval '7 days')
                            """.formatted(invitation, tenant, actor));
                }
                app.commit();
            }
            assertThat(admin.queryForObject("SELECT authz_revision FROM identity.tenants WHERE tenant_id=?",
                    Long.class, tenant)).isEqualTo(beforeInvitation + 1);
            assertThat(admin.queryForObject("""
                    SELECT actor_kind FROM identity.authorization_audit
                    WHERE tenant_id=? AND target_table='tenant_invitations' AND target_id=?
                    """, String.class, tenant, invitation)).isEqualTo("USER");
        }
    }

    private int count(Statement sql) throws Exception {
        try (ResultSet rows = sql.executeQuery("SELECT count(*) FROM identity.tenant_invitations")) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private Flyway flyway(PostgreSQLContainer<?> db, String target) {
        return Flyway.configure().dataSource(db.getJdbcUrl(), "ld_s01_migrator", "test_migrator_password")
                .schemas("identity").locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion(target)).load();
    }
}
