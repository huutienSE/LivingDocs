package com.livingdocs.document;

import java.net.URI;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

/** Verifies V1->V10 Flyway upgrade, V10 constraints, history index and ld_s04_app append-only RLS. */
class ApprovalMigrationIntegrationTest extends PostgresTestSupport {

    @Test
    void upgradingThroughV10_enforcesDecisionConstraintsIndexAndAppendOnlyRls() throws Exception {
        String database = "approval_v10_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = admin(); var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        }
        String url = "jdbc:postgresql://" + URI.create(databaseUrl().substring(5)).getRawAuthority() + "/" + database;
        String adminPassword = CI_DATABASE ? System.getenv("S04_TEST_ADMIN_PASSWORD") : "test-only";
        String flywayPassword = CI_DATABASE ? System.getenv("FLYWAY_PASSWORD") : "test-only";

        UUID tenantA = UUID.randomUUID();
        UUID tenantB = UUID.randomUUID();
        UUID workspaceA = UUID.randomUUID();
        UUID workspaceB = UUID.randomUUID();
        UUID collectionA = UUID.randomUUID();
        UUID collectionB = UUID.randomUUID();
        UUID documentA = UUID.randomUUID();
        UUID documentB = UUID.randomUUID();
        UUID versionA = UUID.randomUUID();
        UUID versionB = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID legacyDecisionId = UUID.randomUUID();

        try (var connection = DriverManager.getConnection(url, "postgres", adminPassword); var sql = connection.createStatement()) {
            sql.execute("CREATE SCHEMA document AUTHORIZATION ld_s04_migrator");
            var config = Flyway.configure()
                    .dataSource(url, "ld_s04_migrator", flywayPassword)
                    .schemas("document")
                    .defaultSchema("document")
                    .createSchemas(false)
                    .locations("classpath:db/migration");

            assertThat(config.target("9").load().migrate().migrationsExecuted).isEqualTo(9);

            sql.execute("INSERT INTO document.document_collections(collection_id,tenant_id,workspace_id,name) VALUES "
                    + "('" + collectionA + "','" + tenantA + "','" + workspaceA + "','col-a'),"
                    + "('" + collectionB + "','" + tenantB + "','" + workspaceB + "','col-b')");
            sql.execute("INSERT INTO document.documents(document_id,tenant_id,collection_id,title,ownership_ref) VALUES "
                    + "('" + documentA + "','" + tenantA + "','" + collectionA + "','doc-a','owner-a'),"
                    + "('" + documentB + "','" + tenantB + "','" + collectionB + "','doc-b','owner-b')");
            sql.execute("INSERT INTO document.document_versions(document_version_id,tenant_id,document_id,version_no,state,review_stage,creator_actor_ref) VALUES "
                    + "('" + versionA + "','" + tenantA + "','" + documentA + "',1,'IN_REVIEW','MANAGER_APPROVAL','creator-a'),"
                    + "('" + versionB + "','" + tenantB + "','" + documentB + "',1,'IN_REVIEW','MANAGER_APPROVAL','creator-b')");
            sql.execute("INSERT INTO document.approval_decisions(approval_decision_id,tenant_id,document_version_id,approver_identity_id,decision,reason,round_no) VALUES "
                    + "('" + legacyDecisionId + "','" + tenantA + "','" + versionA + "','" + actor + "','RETURN_TO_STAFF','legacy reason',1)");

            assertThat(config.target("10").load().migrate().migrationsExecuted).isEqualTo(1);
            config.load().validate();

            try (var rows = sql.executeQuery(
                    "SELECT evidence_refs::text, idempotency_key, resulting_state FROM document.approval_decisions WHERE approval_decision_id='" + legacyDecisionId + "'")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString(1)).isEqualTo("[]");
                assertThat(rows.getString(2)).isNull();
                assertThat(rows.getString(3)).isNull();
            }

            try (var rows = sql.executeQuery(
                    "SELECT count(*) FROM pg_indexes WHERE schemaname='document' AND tablename='approval_decisions' AND indexname='ix_approval_decisions_history'")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getInt(1)).isEqualTo(1);
            }

            // All 4 D1 branches pass ck_approval_decisions_result.
            sql.execute("INSERT INTO document.approval_decisions(tenant_id,document_version_id,approver_identity_id,decision,reason,round_no,idempotency_key,expected_revision,resulting_revision,resulting_state,resulting_stage,response_snapshot) VALUES "
                    + "('" + tenantA + "','" + versionA + "','" + actor + "','RETURN_TO_STAFF','fix',2,'k-rts',0,1,'IN_REVIEW','STAFF_REVIEW','{\"code\":\"MANAGER_DECISION_RECORDED\"}'),"
                    + "('" + tenantA + "','" + versionA + "','" + actor + "','RETURN_TO_DEVELOPER','redo',3,'k-rtd',1,2,'DRAFT',NULL,'{}'),"
                    + "('" + tenantA + "','" + versionA + "','" + actor + "','REJECT','no',4,'k-rej',2,3,'REJECTED',NULL,'{}'),"
                    + "('" + tenantA + "','" + versionA + "','" + actor + "','FINAL_APPROVE',NULL,5,'k-fin',3,4,'APPROVED',NULL,'{}')");

            // CHECK constraint violations on ck_approval_decisions_result.
            assertThatThrownBy(() -> sql.execute(
                    "INSERT INTO document.approval_decisions(tenant_id,document_version_id,approver_identity_id,decision,round_no,idempotency_key,expected_revision,resulting_revision,resulting_state,resulting_stage) VALUES "
                            + "('" + tenantA + "','" + versionA + "','" + actor + "','FINAL_APPROVE',6,'bad-stage',4,5,'APPROVED','MANAGER_APPROVAL')"))
                    .isInstanceOf(SQLException.class).hasStackTraceContaining("ck_approval_decisions_result");
            assertThatThrownBy(() -> sql.execute(
                    "INSERT INTO document.approval_decisions(tenant_id,document_version_id,approver_identity_id,decision,reason,round_no,idempotency_key,expected_revision,resulting_revision,resulting_state,resulting_stage) VALUES "
                            + "('" + tenantA + "','" + versionA + "','" + actor + "','RETURN_TO_STAFF','r',6,'bad-rts',4,5,'IN_REVIEW','MANAGER_APPROVAL')"))
                    .isInstanceOf(SQLException.class).hasStackTraceContaining("ck_approval_decisions_result");
            assertThatThrownBy(() -> sql.execute(
                    "INSERT INTO document.approval_decisions(tenant_id,document_version_id,approver_identity_id,decision,round_no,idempotency_key,expected_revision,resulting_revision,resulting_state,resulting_stage) VALUES "
                            + "('" + tenantA + "','" + versionA + "','" + actor + "','FINAL_APPROVE',6,'bad-rev',4,6,'APPROVED',NULL)"))
                    .isInstanceOf(SQLException.class).hasStackTraceContaining("ck_approval_decisions_result");
            assertThatThrownBy(() -> sql.execute(
                    "INSERT INTO document.approval_decisions(tenant_id,document_version_id,approver_identity_id,decision,round_no,idempotency_key,expected_revision,resulting_revision,resulting_state,resulting_stage) VALUES "
                            + "('" + tenantA + "','" + versionA + "','" + actor + "','FINAL_APPROVE',6,'   ',4,5,'APPROVED',NULL)"))
                    .isInstanceOf(SQLException.class).hasStackTraceContaining("ck_approval_decisions_result");
            assertThatThrownBy(() -> sql.execute(
                    "INSERT INTO document.approval_decisions(tenant_id,document_version_id,approver_identity_id,decision,round_no,idempotency_key,expected_revision,resulting_revision,resulting_state,resulting_stage) VALUES "
                            + "('" + tenantA + "','" + versionA + "','" + actor + "','FINAL_APPROVE',6,'neg-rev',-1,0,'APPROVED',NULL)"))
                    .isInstanceOf(SQLException.class).hasStackTraceContaining("ck_approval_decisions_result");

            // JSONB array / object constraints.
            assertThatThrownBy(() -> sql.execute(
                    "INSERT INTO document.approval_decisions(tenant_id,document_version_id,approver_identity_id,decision,round_no,evidence_refs) VALUES "
                            + "('" + tenantA + "','" + versionA + "','" + actor + "','FINAL_APPROVE',6,'{}'::jsonb)"))
                    .isInstanceOf(SQLException.class).hasStackTraceContaining("ck_approval_decisions_evidence");
            assertThatThrownBy(() -> sql.execute(
                    "INSERT INTO document.approval_decisions(tenant_id,document_version_id,approver_identity_id,decision,round_no,response_snapshot) VALUES "
                            + "('" + tenantA + "','" + versionA + "','" + actor + "','FINAL_APPROVE',6,'[]'::jsonb)"))
                    .isInstanceOf(SQLException.class).hasStackTraceContaining("ck_approval_response_snapshot");

            // UNIQUE constraints on idempotency key and resulting revision.
            assertThatThrownBy(() -> sql.execute(
                    "INSERT INTO document.approval_decisions(tenant_id,document_version_id,approver_identity_id,decision,round_no,idempotency_key,expected_revision,resulting_revision,resulting_state,resulting_stage) VALUES "
                            + "('" + tenantA + "','" + versionA + "','" + actor + "','FINAL_APPROVE',6,'k-fin',4,5,'APPROVED',NULL)"))
                    .isInstanceOf(SQLException.class).hasStackTraceContaining("uq_approval_decisions_request");
            assertThatThrownBy(() -> sql.execute(
                    "INSERT INTO document.approval_decisions(tenant_id,document_version_id,approver_identity_id,decision,round_no,idempotency_key,expected_revision,resulting_revision,resulting_state,resulting_stage) VALUES "
                            + "('" + tenantA + "','" + versionA + "','" + actor + "','FINAL_APPROVE',6,'k-dup-rev',3,4,'APPROVED',NULL)"))
                    .isInstanceOf(SQLException.class).hasStackTraceContaining("uq_approval_decisions_revision");
        }

        // Runtime ld_s04_app role: RLS isolation + append-only (no UPDATE/DELETE).
        try (var appConn = DriverManager.getConnection(url, "ld_s04_app", runtimePassword())) {
            appConn.setAutoCommit(false);
            try (var s = appConn.createStatement()) {
                // Without app.tenant_id set, RLS returns 0 rows.
                try (var rows = s.executeQuery("SELECT count(*) FROM document.approval_decisions")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getLong(1)).isZero();
                }
                s.execute("SELECT set_config('app.tenant_id', '" + tenantB + "', true)");
                try (var rows = s.executeQuery("SELECT count(*) FROM document.approval_decisions WHERE tenant_id = '" + tenantA + "'")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getLong(1)).isZero();
                }
                assertThatThrownBy(() -> s.execute(
                        "INSERT INTO document.approval_decisions(tenant_id,document_version_id,approver_identity_id,decision,round_no) VALUES "
                                + "('" + tenantA + "','" + versionA + "','" + actor + "','FINAL_APPROVE',99)"))
                        .isInstanceOf(SQLException.class);
                appConn.rollback();

                appConn.setAutoCommit(false);
                s.execute("SELECT set_config('app.tenant_id', '" + tenantA + "', true)");
                assertThatThrownBy(() -> s.execute("UPDATE document.approval_decisions SET reason = 'tamper' WHERE approval_decision_id = '" + legacyDecisionId + "'"))
                        .isInstanceOf(SQLException.class).hasMessageContaining("permission denied");
                appConn.rollback();

                appConn.setAutoCommit(false);
                s.execute("SELECT set_config('app.tenant_id', '" + tenantA + "', true)");
                assertThatThrownBy(() -> s.execute("DELETE FROM document.approval_decisions WHERE approval_decision_id = '" + legacyDecisionId + "'"))
                        .isInstanceOf(SQLException.class).hasMessageContaining("permission denied");
                appConn.rollback();
            }
        }
    }
}
