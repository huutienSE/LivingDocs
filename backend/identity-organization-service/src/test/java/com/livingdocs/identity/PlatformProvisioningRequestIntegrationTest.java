package com.livingdocs.identity;

import com.jayway.jsonpath.JsonPath;
import com.livingdocs.identity.dto.request.PlatformProvisioningDecisionRequest;
import com.livingdocs.identity.security.JwtTokenIssuer;
import com.livingdocs.identity.security.TenantContext;
import com.livingdocs.identity.service.PlatformProvisioningRequestService;
import com.livingdocs.identity.service.RegistrationService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.sql.DriverManager;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.node.JsonNodeFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("db")
@Testcontainers
class PlatformProvisioningRequestIntegrationTest {
    private static final String ROOT = "/api/v1/platform/tenant-provisioning-requests";
    private static final String OWN = "/api/v1/tenant-provisioning-requests";
    private static final String BODY = "{\"organizationName\":\"Decision test\",\"purpose\":\"Provisioning test\"}";
    private static final String REASON = "Reviewed organization requirements";
    private static final String MIGRATOR_PASSWORD = "test_migrator_password";
    private static final UUID BASELINE_REQUEST = UUID.randomUUID();

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("livingdocs").withUsername("postgres").withPassword("postgres")
            .withInitScript("s01-test-schema.sql");

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) throws Exception {
        admin().execute("CREATE ROLE ld_s01_migrator LOGIN NOBYPASSRLS PASSWORD '" + MIGRATOR_PASSWORD + "'");
        admin().execute("ALTER SCHEMA identity OWNER TO ld_s01_migrator");
        migration(DB.getJdbcUrl()).target("14").load().migrate();
        UUID historical = UUID.randomUUID();
        admin().update("INSERT INTO identity.identities(identity_id, email, status) VALUES (?, ?, 'ACTIVE')",
                historical, "existing-" + historical + "@example.test");
        admin().update("""
                INSERT INTO identity.tenant_provisioning_requests
                    (request_id, requester_identity_id, idempotency_key, request_sha256, organization_name)
                VALUES (?, ?, ?, ?, 'V14 request')
                """, BASELINE_REQUEST, historical, UUID.randomUUID(), "0".repeat(64));

        properties.add("DB_URL", DB::getJdbcUrl);
        properties.add("DB_SCHEMA", () -> "identity");
        properties.add("DB_USERNAME", () -> "ld_s01_app");
        properties.add("DB_PASSWORD", () -> "test_app_password");
        properties.add("FLYWAY_USERNAME", () -> "ld_s01_migrator");
        properties.add("FLYWAY_PASSWORD", () -> MIGRATOR_PASSWORD);
        var keys = KeyPairGenerator.getInstance("RSA");
        keys.initialize(2048);
        var pair = keys.generateKeyPair();
        Path signing = pem("PRIVATE KEY", pair.getPrivate().getEncoded());
        Path verification = pem("PUBLIC KEY", pair.getPublic().getEncoded());
        properties.add("livingdocs.security.jwt.private-key-path", signing::toString);
        properties.add("livingdocs.security.jwt.public-key-path", verification::toString);
        properties.add("livingdocs.security.jwt.previous-public-key-path", () -> "");
    }

    @Autowired MockMvc mvc;
    @Autowired JwtTokenIssuer tokens;
    @Autowired RegistrationService registration;
    @Autowired JdbcTemplate runtime;
    @Autowired TenantContext context;
    @Autowired PlatformProvisioningRequestService service;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void createsQueueDecisionAndImmutableReplayWithoutTenantSideEffects() throws Exception {
        Actor requester = register();
        Actor platform = platformAdmin();
        UUID target = submit(requester);
        var original = readCounts(requester);
        queue(platform).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.items[0].requestId").value(target.toString()))
                .andExpect(jsonPath("$.data.items[0].version").value(0))
                .andExpect(jsonPath("$.data.items[0].idempotencyKey").doesNotExist());
        mvc.perform(get(ROOT).param("status", "PENDING").param("page", "2147483647")
                        .header("Authorization", platform.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
        mvc.perform(get(ROOT).param("page", "-1").header("Authorization", platform.bearer()))
                .andExpect(status().isBadRequest());
        UUID key = UUID.randomUUID();
        decide(platform, target, key, "APPROVE", REASON, 99)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PROVISIONING_REQUEST_VERSION_CONFLICT"));
        var first = decide(platform, target, key, "APPROVE", " " + REASON + " ", 0)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("APPROVED"))
                .andExpect(jsonPath("$.data.version").value(1)).andReturn();
        assertThat(admin().queryForObject("""
                SELECT actor_identity_id FROM identity.tenant_provisioning_request_audit
                WHERE request_id=? AND action='REQUEST_DECIDED'
                """, UUID.class, target)).isEqualTo(platform.id());
        assertThat(admin().queryForObject("""
                SELECT correlation_id FROM identity.tenant_provisioning_request_audit
                WHERE request_id=? AND action='REQUEST_DECIDED'
                """, String.class, target)).isEqualTo(first.getResponse().getHeader("X-Correlation-ID"));
        own(requester).andExpect(jsonPath("$.data.items[0].status").value("APPROVED"));
        // Simulates a later PR3 transition to exercise the immutable receipt.
        admin().update("UPDATE identity.tenant_provisioning_requests SET status='PROVISIONED',row_version=2 WHERE request_id=?",
                target);
        decide(platform, target, key, "APPROVE", REASON, 0).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"))
                .andExpect(jsonPath("$.data.version").value(1));
        decide(platform, target, key, "APPROVE", REASON, 1).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
        decide(platform, target, UUID.randomUUID(), "REJECT", REASON, 0).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PROVISIONING_REQUEST_ALREADY_DECIDED"));
        assertThat(decisionCount(target)).isEqualTo(1);
        assertThat(readCounts(requester)).isEqualTo(original);
    }

    @Test
    void enforcesSubmitAndApprovalEligibilityAndKeepsRejectionAvailable() throws Exception {
        Actor platform = platformAdmin();
        Actor requester = register();
        UUID firstKey = UUID.randomUUID();
        UUID ownRequest = newRequest(requester, firstKey);
        makeAdmin(requester);
        submit(requester, UUID.randomUUID()).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PLATFORM_ADMIN_PROVISIONING_REQUEST_FORBIDDEN"));
        submit(requester, firstKey).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.requestId").value(ownRequest.toString()));
        own(requester).andExpect(jsonPath("$.data.totalElements").value(1));
        assertThat(admin().queryForObject("""
                SELECT count(*) FROM identity.tenant_provisioning_request_audit WHERE request_id=?
                """, Long.class, ownRequest)).isEqualTo(1);
        decide(platform, ownRequest, UUID.randomUUID(), "APPROVE", REASON, 0)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PROVISIONING_REQUESTER_INELIGIBLE"));
        // No separate self-decision rule. An authorized Admin can close a previous ineligible request.
        decide(requester, ownRequest, UUID.randomUUID(), "REJECT", REASON, 0).andExpect(status().isOk());

        Actor disabled = register();
        UUID disabledKey = UUID.randomUUID();
        UUID disabledRequest = newRequest(disabled, disabledKey);
        admin().update("UPDATE identity.identities SET status='DISABLED' WHERE identity_id=?", disabled.id());
        submit(disabled, disabledKey).andExpect(status().isForbidden());
        decide(platform, disabledRequest, UUID.randomUUID(), "APPROVE", REASON, 0)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PROVISIONING_REQUESTER_INELIGIBLE"));
        decide(platform, disabledRequest, UUID.randomUUID(), "REJECT", REASON, 0).andExpect(status().isOk());

        Actor tenantMember = register();
        UUID memberRequest = submit(tenantMember);
        createTenantOwner(tenantMember);
        decide(platform, memberRequest, UUID.randomUUID(), "APPROVE", REASON, 0)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PROVISIONING_REQUESTER_INELIGIBLE"));
        decide(platform, memberRequest, UUID.randomUUID(), "REJECT", REASON, 0).andExpect(status().isOk());

        Actor retry = register();
        UUID rejected = submit(retry);
        decide(platform, rejected, UUID.randomUUID(), "REJECT", REASON, 0).andExpect(status().isOk());
        assertThat(submit(retry)).isNotEqualTo(rejected);
        own(retry).andExpect(jsonPath("$.data.totalElements").value(2));
    }

    @Test
    void enforcesFreshPermissionBeforeLookupOrReplayAndMaintainsPrivilegedDbBoundary() throws Exception {
        Actor platform = platformAdmin();
        Actor user = register();
        UUID target = submit(user);
        createTenantOwner(user);
        UUID key = UUID.randomUUID();
        mvc.perform(get(ROOT)).andExpect(status().isUnauthorized());
        queue(user).andExpect(status().isForbidden());
        decide(user, target, key, "APPROVE", REASON, 0).andExpect(status().isForbidden());
        decide(platform, UUID.randomUUID(), key, "APPROVE", REASON, 0).andExpect(status().isNotFound());
        mvc.perform(post(ROOT + "/{id}/decisions", target).header("Authorization", platform.bearer())
                        .header("Idempotency-Key", key).contentType(APPLICATION_JSON)
                        .content("{\"decision\":\"REJECT\",\"reason\":\"Invalid version\",\"expectedVersion\":\"0\"}"))
                .andExpect(status().isBadRequest());
        decide(platform, target, key, "REJECT", REASON, 0).andExpect(status().isOk());
        revoke(platform);
        decide(platform, target, key, "REJECT", REASON, 0).andExpect(status().isForbidden());
        queue(platform).andExpect(status().isForbidden());
        assertThat(decisionCount(target)).isEqualTo(1);

        Actor currentAdmin = platformAdmin();
        assertThat(context.readForIdentity(currentAdmin.id(), () -> runtime.queryForObject(
                "SELECT count(*) FROM identity.tenant_provisioning_requests WHERE request_id=?", Long.class, target)))
                .isZero();
        assertThatThrownBy(() -> runtime.update(
                "UPDATE identity.tenant_provisioning_requests SET status='REJECTED' WHERE request_id=?", target))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> runtime.queryForObject(
                "SELECT count(*) FROM identity.tenant_provisioning_request_audit", Long.class))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> runtime.queryForObject(
                "SELECT total_elements FROM identity.list_platform_provisioning_requests('PENDING',0,1)", Long.class))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void racingDecisionsProduceOneReceiptAndRollbackLeavesRequestPending() throws Exception {
        Actor a = platformAdmin();
        Actor b = platformAdmin();
        Actor requester = register();
        UUID target = submit(requester);
        var body = new PlatformProvisioningDecisionRequest(JsonNodeFactory.instance.stringNode("APPROVE"),
                JsonNodeFactory.instance.stringNode(REASON), JsonNodeFactory.instance.numberNode(0));
        assertThatThrownBy(() -> new TransactionTemplate(transactions).execute(tx -> {
            service.decide(a.id(), target, UUID.randomUUID(), body, "rollback-proof");
            throw new IllegalStateException("abort decision");
        })).hasMessage("abort decision");
        own(requester).andExpect(jsonPath("$.data.items[0].status").value("PENDING"));
        assertThat(decisionCount(target)).isZero();

        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var barrier = new CyclicBarrier(2);
            var first = pool.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return decide(a, target, UUID.randomUUID(), "APPROVE", REASON, 0).andReturn().getResponse().getStatus();
            });
            var second = pool.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return decide(b, target, UUID.randomUUID(), "REJECT", REASON, 0).andReturn().getResponse().getStatus();
            });
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        }
        assertThat(decisionCount(target)).isEqualTo(1);
    }

    @Test
    void decisionWaitingOnAssignmentRevocationFailsClosed() throws Exception {
        Actor a = platformAdmin();
        UUID target = submit(register());
        try (var pool = Executors.newVirtualThreadPerTaskExecutor();
             var db = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword())) {
            db.setAutoCommit(false);
            try (var revoke = db.prepareStatement("""
                    UPDATE identity.platform_role_assignments SET status='REVOKED', ended_at=CURRENT_TIMESTAMP
                    WHERE identity_id=?
                    """)) {
                revoke.setObject(1, a.id());
                revoke.executeUpdate();
            }
            var decision = pool.submit(() -> decide(a, target, UUID.randomUUID(), "APPROVE", REASON, 0)
                    .andReturn().getResponse().getStatus());
            try {
                waitForDecisionLock();
            } finally {
                db.commit();
            }
            assertThat(decision.get(8, TimeUnit.SECONDS)).isEqualTo(403);
        }
        assertThat(decisionCount(target)).isZero();
    }

    @Test
    void approvalWaitingOnMembershipInsertRechecksEligibility() throws Exception {
        Actor platform = platformAdmin();
        Actor requester = register();
        UUID target = submit(requester);
        UUID tenant = UUID.randomUUID();
        admin().update("INSERT INTO identity.tenants(tenant_id, name) VALUES (?, 'Race Tenant')", tenant);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor();
             var db = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword())) {
            db.setAutoCommit(false);
            try (var insert = db.prepareStatement("""
                    INSERT INTO identity.tenant_memberships (tenant_id, identity_id) VALUES (?, ?)
                    """)) {
                insert.setObject(1, tenant);
                insert.setObject(2, requester.id());
                insert.executeUpdate();
            }
            var result = pool.submit(() -> decide(platform, target, UUID.randomUUID(), "APPROVE", REASON, 0)
                    .andReturn().getResponse());
            try {
                waitForDecisionLock();
            } finally {
                db.commit();
            }
            var denied = result.get(8, TimeUnit.SECONDS);
            assertThat(denied.getStatus()).isEqualTo(409);
            assertThat(JsonPath.<String>read(denied.getContentAsString(), "$.code"))
                    .isEqualTo("PROVISIONING_REQUESTER_INELIGIBLE");
        }
        own(requester).andExpect(jsonPath("$.data.items[0].status").value("PENDING"));
        assertThat(decisionCount(target)).isZero();
    }

    @Test
    void upgradeKeepsV14DataAndAuditsPlatformCatalogWithoutChangingTenantRevision() {
        assertThat(admin().queryForObject("""
                SELECT installed_by FROM identity.flyway_schema_history WHERE version='15' AND success
                """, String.class)).isEqualTo("ld_s01_migrator");
        assertThat(admin().queryForObject("""
                SELECT status FROM identity.tenant_provisioning_requests WHERE request_id=?
                """, String.class, BASELINE_REQUEST)).isEqualTo("PENDING");
        assertThat(admin().queryForObject("""
                SELECT count(*) FROM identity.tenant_provisioning_request_audit WHERE request_id=?
                """, Long.class, BASELINE_REQUEST)).isEqualTo(1);
        assertThat(admin().queryForObject("""
                SELECT count(*) FROM identity.platform_authorization_audit
                WHERE action='PLATFORM_PERMISSION_CATALOG_CHANGED' AND actor_identity_id IS NULL
                  AND db_actor_name='ld_s01_migrator'
                  AND reason LIKE 'INSERT platform role permission: PLATFORM_ADMIN / PLATFORM_PROVISIONING_REQUEST_%'
                """, Long.class)).isEqualTo(2);
        long tenantBefore = admin().queryForObject("SELECT coalesce(sum(authz_revision),0) FROM identity.tenants", Long.class);
        long revision = platformRevision();
        // A temporary catalog change is rolled back on the test connection.
        try (var db = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword())) {
            db.setAutoCommit(false);
            try (var statement = db.createStatement()) {
                statement.executeUpdate("DELETE FROM identity.role_permissions WHERE role_code='PLATFORM_ADMIN'"
                        + " AND permission_code='PLATFORM_PROVISIONING_REQUEST_READ'");
                try (var result = statement.executeQuery("SELECT authz_revision FROM identity.platform_authority_state")) {
                    assertThat(result.next()).isTrue();
                    assertThat(result.getLong(1)).isEqualTo(revision + 1);
                }
            }
            db.rollback();
        } catch (java.sql.SQLException ex) {
            throw new IllegalStateException(ex);
        }
        assertThat(platformRevision()).isEqualTo(revision);
        assertThat(admin().queryForObject("SELECT coalesce(sum(authz_revision),0) FROM identity.tenants", Long.class))
                .isEqualTo(tenantBefore);
    }

    @Test
    void freshMigrationsUseNamedMigratorAndPreserveForceRls() {
        admin().execute("CREATE DATABASE liv191_fresh");
        String url = DB.getJdbcUrl().replace("/livingdocs", "/liv191_fresh");
        var fresh = new JdbcTemplate(new DriverManagerDataSource(url, DB.getUsername(), DB.getPassword()));
        fresh.execute("CREATE SCHEMA identity AUTHORIZATION ld_s01_migrator");
        fresh.execute("GRANT USAGE ON SCHEMA identity TO ld_s01_app");
        assertThat(migration(url).load().migrate().migrationsExecuted).isEqualTo(18);
        assertThat(fresh.queryForObject("""
                SELECT installed_by FROM identity.flyway_schema_history WHERE version='18' AND success
                """, String.class)).isEqualTo("ld_s01_migrator");
        assertThat(fresh.queryForObject("""
                SELECT count(*) FROM pg_class c JOIN pg_namespace n ON c.relnamespace=n.oid
                WHERE n.nspname='identity' AND c.relname IN
                    ('external_identities','oauth_contexts') AND c.relforcerowsecurity
                """, Long.class)).isEqualTo(2);
        assertThat(fresh.queryForObject("""
                SELECT count(*) FROM pg_class c JOIN pg_namespace n ON c.relnamespace=n.oid
                WHERE n.nspname='identity' AND c.relname IN
                    ('tenant_provisioning_requests','tenant_provisioning_request_audit') AND c.relforcerowsecurity
                """, Long.class)).isEqualTo(2);
        assertThat(fresh.queryForObject("""
                SELECT has_table_privilege('ld_s01_app', 'identity.tenant_provisioning_requests', 'UPDATE')
                """, Boolean.class)).isFalse();
    }

    @Test
    void springdocExposesConcretePlatformContractWithoutProvisioningRoute() throws Exception {
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['" + ROOT + "'].get.operationId").value("api013_get"))
                .andExpect(jsonPath("$.paths['" + ROOT + "/{requestId}/decisions'].post.operationId").value("api014_post"))
                .andExpect(jsonPath("$.components.schemas.PlatformProvisioningDecisionRequest.properties.reason.minLength").value(8))
                .andExpect(jsonPath("$.components.schemas.AccessContextResponse.properties.platformAuthority").exists())
                .andExpect(jsonPath("$.paths['/api/v1/platform/tenants'].post.operationId").value("api015_post"));
    }

    private static void waitForDecisionLock() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            Boolean blocked = admin().queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM pg_stat_activity
                    WHERE usename='ld_s01_app' AND wait_event_type='Lock'
                      AND query LIKE '%decide_platform_provisioning_request%')
                    """, Boolean.class);
            if (Boolean.TRUE.equals(blocked)) return;
            Thread.sleep(25);
        }
        throw new AssertionError("Decision did not wait on the concurrent authority change");
    }

    private Actor register() {
        UUID id = registration.registerLocal("liv191-" + UUID.randomUUID() + "@example.test", "Secure-Password123!");
        return new Actor(id, "Bearer " + tokens.issue(id));
    }

    private Actor platformAdmin() {
        Actor actor = register();
        makeAdmin(actor);
        return actor;
    }

    private void makeAdmin(Actor actor) {
        admin().update("INSERT INTO identity.platform_role_assignments(identity_id, role_code) VALUES (?, 'PLATFORM_ADMIN')",
                actor.id());
    }

    private void revoke(Actor actor) {
        admin().update("""
                UPDATE identity.platform_role_assignments SET status='REVOKED', ended_at=CURRENT_TIMESTAMP
                WHERE identity_id=?
                """, actor.id());
    }

    private void createTenantOwner(Actor actor) {
        UUID tenant = UUID.randomUUID();
        admin().update("INSERT INTO identity.tenants(tenant_id, name) VALUES (?, 'Test Tenant')", tenant);
        UUID membership = admin().queryForObject("""
                INSERT INTO identity.tenant_memberships (tenant_id, identity_id) VALUES (?, ?) RETURNING membership_id
                """, UUID.class, tenant, actor.id());
        admin().update("""
                INSERT INTO identity.tenant_role_assignments (tenant_id, tenant_membership_id, role_code)
                VALUES (?, ?, 'TENANT_OWNER')
                """, tenant, membership);
    }

    private List<Long> readCounts(Actor requester) {
        return List.of(admin().queryForObject("SELECT count(*) FROM identity.tenants", Long.class),
                admin().queryForObject("SELECT count(*) FROM identity.tenant_memberships WHERE identity_id=?",
                        Long.class, requester.id()),
                admin().queryForObject("SELECT count(*) FROM identity.tenant_role_assignments", Long.class));
    }

    private UUID submit(Actor actor) throws Exception {
        return newRequest(actor, UUID.randomUUID());
    }

    private UUID newRequest(Actor actor, UUID key) throws Exception {
        var response = submit(actor, key).andExpect(status().isCreated()).andReturn().getResponse();
        return UUID.fromString(JsonPath.read(response.getContentAsString(), "$.data.requestId"));
    }

    private ResultActions submit(Actor actor, UUID key) throws Exception {
        return mvc.perform(post(OWN).header("Authorization", actor.bearer()).header("Idempotency-Key", key)
                .contentType(APPLICATION_JSON).content(BODY));
    }

    private ResultActions own(Actor actor) throws Exception {
        return mvc.perform(get(OWN + "/me").header("Authorization", actor.bearer())).andExpect(status().isOk());
    }

    private ResultActions queue(Actor actor) throws Exception {
        return mvc.perform(get(ROOT).header("Authorization", actor.bearer()));
    }

    private ResultActions decide(Actor actor, UUID target, UUID key, String decision, String reason, long version)
            throws Exception {
        String body = """
                {"decision":"%s","reason":"%s","expectedVersion":%d}
                """.formatted(decision, reason, version);
        return mvc.perform(post(ROOT + "/{target}/decisions", target).header("Authorization", actor.bearer())
                .header("Idempotency-Key", key).contentType(APPLICATION_JSON).content(body));
    }

    private long decisionCount(UUID request) {
        return admin().queryForObject("""
                SELECT count(*) FROM identity.tenant_provisioning_request_audit
                WHERE request_id=? AND action='REQUEST_DECIDED'
                """, Long.class, request);
    }

    private long platformRevision() {
        return admin().queryForObject("SELECT authz_revision FROM identity.platform_authority_state", Long.class);
    }

    private static JdbcTemplate admin() {
        return new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword()));
    }

    private static org.flywaydb.core.api.configuration.FluentConfiguration migration(String url) {
        return Flyway.configure().dataSource(url, "ld_s01_migrator", MIGRATOR_PASSWORD)
                .schemas("identity").locations("classpath:db/migration");
    }

    private static Path pem(String type, byte[] encoded) throws Exception {
        Path path = Files.createTempFile("liv191-test-jwt-", ".pem");
        path.toFile().deleteOnExit();
        Files.writeString(path, "-----BEGIN " + type + "-----\n" +
                Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(encoded) +
                "\n-----END " + type + "-----\n", StandardCharsets.US_ASCII);
        return path;
    }

    private record Actor(UUID id, String bearer) {}
}
