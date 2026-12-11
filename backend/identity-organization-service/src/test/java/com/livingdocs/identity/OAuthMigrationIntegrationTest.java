package com.livingdocs.identity;

import static org.assertj.core.api.Assertions.*;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.DriverManager;

class OAuthMigrationIntegrationTest {
    @Test
    void upgradesExistingV17WithoutChangingIdentityAndRerunsSafely() throws Exception {
        try (var postgres =
                new PostgreSQLContainer<>("postgres:17")
                        .withUsername("postgres")
                        .withPassword("postgres")
                        .withDatabaseName("livingdocs")
                        .withInitScript("s01-test-schema.sql")) {
            postgres.start();
            var config =
                    Flyway.configure()
                            .dataSource(
                                    postgres.getJdbcUrl(),
                                    postgres.getUsername(),
                                    postgres.getPassword())
                            .schemas("identity")
                            .defaultSchema("identity")
                            .locations("classpath:db/migration");
            config.target("17").load().migrate();
            try (var conn =
                            DriverManager.getConnection(
                                    postgres.getJdbcUrl(),
                                    postgres.getUsername(),
                                    postgres.getPassword());
                    var sql = conn.createStatement()) {
                sql.execute(
                        "insert into identity.identities(identity_id,email,password_hash) values"
                            + " ('00000000-0000-0000-0000-000000000139','upgrade@example.org','existing-hash')");
            }
            var flyway =
                    Flyway.configure()
                            .dataSource(
                                    postgres.getJdbcUrl(),
                                    postgres.getUsername(),
                                    postgres.getPassword())
                            .schemas("identity")
                            .defaultSchema("identity")
                            .locations("classpath:db/migration")
                            .target("18")
                            .load();
            assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(flyway.migrate().migrationsExecuted).isZero();
            flyway.validate();
            try (var conn =
                            DriverManager.getConnection(
                                    postgres.getJdbcUrl(), "ld_s01_app", "test_app_password");
                    var sql = conn.createStatement();
                    var result =
                            sql.executeQuery(
                                    "select password_hash from identity.identities where"
                                        + " identity_id='00000000-0000-0000-0000-000000000139'")) {
                assertThat(result.next()).isTrue();
                assertThat(result.getString(1)).isEqualTo("existing-hash");
            }
        }
    }
}
