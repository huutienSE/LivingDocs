package com.livingdocs.identity;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UserProfileAndPreferencesMigrationTest {
    @Test
    void upgradesV20ToV21AndPreservesPrivilegeAndRlsInvariants() {
        try (PostgreSQLContainer<?> db = database()) {
            db.start();
            assertThat(flyway(db, "20").migrate().migrationsExecuted).isEqualTo(20);
            assertThat(flyway(db, null).migrate().migrationsExecuted).isEqualTo(1);
            assertMigrationState(db);
            assertOwnRowIsolation(db);
        }
    }

    @Test
    void freshDatabaseMigrationAppliesAllTwentyOneMigrationsCleanly() {
        try (PostgreSQLContainer<?> db = database()) {
            db.start();
            assertThat(flyway(db, null).migrate().migrationsExecuted).isEqualTo(21);
            assertMigrationState(db);
        }
    }

    private PostgreSQLContainer<?> database() {
        return new PostgreSQLContainer<>("postgres:17")
                .withDatabaseName("livingdocs").withUsername("postgres").withPassword("postgres")
                .withInitScript("s01-test-schema.sql");
    }

    private Flyway flyway(PostgreSQLContainer<?> db, String target) {
        var configuration = Flyway.configure().dataSource(db.getJdbcUrl(), "postgres", "postgres")
                .schemas("identity").locations("classpath:db/migration");
        if (target != null) configuration.target(MigrationVersion.fromVersion(target));
        return configuration.load();
    }

    private void assertMigrationState(PostgreSQLContainer<?> db) {
        JdbcTemplate admin = admin(db);
        assertThat(admin.queryForObject("SELECT count(*) FROM identity.flyway_schema_history WHERE success", Integer.class))
                .isEqualTo(21);
        assertThat(admin.queryForObject("""
                SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'identity' AND c.relkind = 'r' AND c.relrowsecurity
                """, Integer.class)).isEqualTo(23);
        assertThat(admin.queryForObject("""
                SELECT count(*) FROM pg_class c
                WHERE c.oid IN ('identity.user_profiles'::regclass,
                                'identity.user_notification_preferences'::regclass)
                  AND c.relrowsecurity AND c.relforcerowsecurity
                """, Integer.class)).isEqualTo(2);
        assertThat(admin.queryForObject("""
                SELECT has_any_column_privilege('ld_s01_app', 'identity.identities', 'UPDATE')
                """, Boolean.class)).isFalse();
        assertThat(admin.queryForObject("""
                SELECT has_table_privilege('ld_s01_app', 'identity.user_profiles', 'DELETE')
                    OR has_table_privilege('ld_s01_app', 'identity.user_notification_preferences', 'DELETE')
                """, Boolean.class)).isFalse();
        assertThat(admin.queryForObject("""
                SELECT has_column_privilege('ld_s01_app', 'identity.user_profiles', 'display_name', 'UPDATE')
                    AND has_column_privilege('ld_s01_app', 'identity.user_notification_preferences', 'email_enabled', 'UPDATE')
                """, Boolean.class)).isTrue();
    }

    private void assertOwnRowIsolation(PostgreSQLContainer<?> db) {
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        JdbcTemplate admin = admin(db);
        admin.update("INSERT INTO identity.identities(identity_id, email, status) VALUES (?, ?, 'ACTIVE')",
                owner, "liv204-owner-" + owner + "@example.test");
        admin.update("INSERT INTO identity.identities(identity_id, email, status) VALUES (?, ?, 'ACTIVE')",
                other, "liv204-other-" + other + "@example.test");

        var appDataSource = new DriverManagerDataSource(db.getJdbcUrl(), "ld_s01_app", "test_app_password");
        JdbcTemplate app = new JdbcTemplate(appDataSource);
        TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(appDataSource));
        transaction.execute(status -> {
            setIdentity(app, owner);
            app.update("INSERT INTO identity.user_profiles(identity_id, display_name) VALUES (?, 'Owner')", owner);
            app.update("""
                    INSERT INTO identity.user_notification_preferences(identity_id, in_app_enabled)
                    VALUES (?, false)
                    """, owner);
            return null;
        });

        transaction.execute(status -> {
            setIdentity(app, other);
            assertThat(app.queryForObject("SELECT count(*) FROM identity.user_profiles WHERE identity_id = ?",
                    Integer.class, owner)).isZero();
            assertThat(app.update("UPDATE identity.user_profiles SET display_name = 'Cross identity' WHERE identity_id = ?",
                    owner)).isZero();
            assertThat(app.queryForObject("SELECT count(*) FROM identity.user_notification_preferences WHERE identity_id = ?",
                    Integer.class, owner)).isZero();
            assertThat(app.update("UPDATE identity.user_notification_preferences SET email_enabled = false WHERE identity_id = ?",
                    owner)).isZero();
            return null;
        });

        assertThatThrownBy(() -> transaction.execute(status -> {
            setIdentity(app, other);
            app.update("INSERT INTO identity.user_profiles(identity_id, display_name) VALUES (?, 'Impersonated')", owner);
            return null;
        })).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> transaction.execute(status -> {
            setIdentity(app, other);
            app.update("""
                    INSERT INTO identity.user_notification_preferences(identity_id, email_enabled)
                    VALUES (?, false)
                    """, owner);
            return null;
        })).isInstanceOf(DataAccessException.class);
        assertThat(admin.queryForObject("SELECT display_name FROM identity.user_profiles WHERE identity_id = ?",
                String.class, owner)).isEqualTo("Owner");
        assertThat(admin.queryForObject("SELECT email_enabled FROM identity.user_notification_preferences WHERE identity_id = ?",
                Boolean.class, owner)).isTrue();
    }

    private void setIdentity(JdbcTemplate app, UUID identity) {
        app.queryForObject("SELECT set_config('app.identity_id', ?, true)", String.class, identity.toString());
    }

    private JdbcTemplate admin(PostgreSQLContainer<?> db) {
        return new JdbcTemplate(new DriverManagerDataSource(db.getJdbcUrl(), "postgres", "postgres"));
    }
}
