package com.livingdocs.identity;

import com.jayway.jsonpath.JsonPath;
import com.livingdocs.identity.security.JwtTokenIssuer;
import com.livingdocs.identity.security.TenantContext;
import com.livingdocs.identity.service.RegistrationService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.sql.DriverManager;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("db")
@Testcontainers
class PlatformTenantProvisioningIntegrationTest {
    private static final String PROVISION = "/api/v1/platform/tenants";
    private static final String OWN = "/api/v1/tenant-provisioning-requests";
    private static final String DECISIONS = "/api/v1/platform/tenant-provisioning-requests/{id}/decisions";
    private static final String CONTEXT = "/api/v1/users/me/access-context";
    private static final String MIGRATOR_PASSWORD = "test_migrator_password";
    private static final UUID UPGRADABLE_REQUEST = UUID.randomUUID();

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("livingdocs").withUsername("postgres").withPassword("postgres")
            .withInitScript("s01-test-schema.sql");

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) throws Exception {
        JdbcTemplate admin = admin();
        admin.execute("CREATE ROLE ld_s01_migrator LOGIN NOBYPASSRLS PASSWORD '" + MIGRATOR_PASSWORD + "'");
        admin.execute("ALTER SCHEMA identity OWNER TO ld_s01_migrator");
        Flyway.configure().dataSource(DB.getJdbcUrl(), "ld_s01_migrator", MIGRATOR_PASSWORD)
                .schemas("identity").locations("classpath:db/migration").target("15").load().migrate();
        UUID original = UUID.randomUUID();
        admin.update("INSERT INTO identity.identities (identity_id,email) VALUES (?,?)",
                original, "historical-" + original + "@example.test");
        admin.update("""
                INSERT INTO identity.tenant_provisioning_requests
                    (request_id, requester_identity_id, idempotency_key, request_sha256, organization_name)
                VALUES (?, ?, ?, ?, 'V15 historical request')
                """, UPGRADABLE_REQUEST, original, UUID.randomUUID(), "0".repeat(64));
        properties.add("DB_URL", DB::getJdbcUrl);
        properties.add("DB_SCHEMA", () -> "identity");
        properties.add("DB_USERNAME", () -> "ld_s01_app");
        properties.add("DB_PASSWORD", () -> "test_app_password");
        properties.add("FLYWAY_USERNAME", () -> "ld_s01_migrator");
        properties.add("FLYWAY_PASSWORD", () -> MIGRATOR_PASSWORD);
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var keys = generator.generateKeyPair();
        Path privateKey = pem("PRIVATE KEY", keys.getPrivate().getEncoded());
        Path publicKey = pem("PUBLIC KEY", keys.getPublic().getEncoded());
        properties.add("livingdocs.security.jwt.private-key-path", privateKey::toString);
        properties.add("livingdocs.security.jwt.public-key-path", publicKey::toString);
        properties.add("livingdocs.security.jwt.previous-public-key-path", () -> "");
    }

    @Autowired MockMvc mvc;
    @Autowired RegistrationService registration;
    @Autowired JwtTokenIssuer jwt;
    @Autowired TenantContext context;
    @Autowired JdbcTemplate runtime;

    @Test
    void provisionsOwnerAtomicallyAndReplaysWithOriginalIdentitySession() throws Exception {
        Actor platform = adminActor();
        Actor requester = actor();
        Approval pending = approve(platform, requester);
        UUID key = UUID.randomUUID();
        var first = provision(platform, pending.request(), key, 1).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.tenantName").value("Provisioned organization"))
                .andExpect(jsonPath("$.data.initialOwnerIdentityId").value(requester.id().toString()))
                .andReturn().getResponse();
        UUID tenant = id(first.getContentAsString(), "$.data.tenantId");
        UUID membership = id(first.getContentAsString(), "$.data.initialOwnerMembershipId");
        var replay = provision(platform, pending.request(), key, 1).andExpect(status().isOk()).andReturn();
        assertThat(replay.getResponse().getContentAsString()).isEqualTo(first.getContentAsString());
        provision(platform, pending.request(), UUID.randomUUID(), 1).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PROVISIONING_REQUEST_ALREADY_PROVISIONED"));
        approveReplay(platform, pending).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("APPROVED"));

        mvc.perform(get(CONTEXT).header("Authorization", requester.bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tenantId").value(tenant.toString()))
                .andExpect(jsonPath("$.data.tenantRoles[0]").value("TENANT_OWNER"))
                .andExpect(jsonPath("$.data.workspaceGrants").isEmpty())
                .andExpect(jsonPath("$.data.authzRevision").value(4));
        assertThat(admin().queryForObject("""
                SELECT identity_id FROM identity.tenant_memberships WHERE membership_id=? AND status='ACTIVE'
                """, UUID.class, membership)).isEqualTo(requester.id());
        assertThat(admin().queryForObject("""
                SELECT count(*) FROM identity.authorization_audit
                WHERE tenant_id=? AND actor_identity_id=? AND actor_kind='USER'
                  AND target_table IN ('tenants','tenant_memberships','tenant_role_assignments')
                """, Integer.class, tenant, platform.id())).isEqualTo(3);
        assertThat(executionAudits(pending.request())).isEqualTo(1);
        assertThat(state(pending.request())).isEqualTo("PROVISIONED:2");

        mvc.perform(post("/api/v1/tenants/{tenantId}/workspaces", tenant)
                        .header("Authorization", requester.bearer()).header("Idempotency-Key", UUID.randomUUID())
                        .contentType(APPLICATION_JSON).content("{\"name\":\"First Workspace\"}"))
                .andExpect(status().isCreated());
    }

    @Test
    void actorKeyCannotBeUsedAcrossDifferentRequestsEvenConcurrently() throws Exception {
        Actor admin = adminActor();
        Approval first = approve(admin, actor());
        Approval second = approve(admin, actor());
        UUID key = UUID.randomUUID();
        var outcomes = race(() -> provision(admin, first.request(), key, 1).andReturn().getResponse(),
                () -> provision(admin, second.request(), key, 1).andReturn().getResponse());
        assertThat(outcomes).extracting(r -> r.getStatus()).containsExactlyInAnyOrder(201, 409);
        var conflict = outcomes.stream().filter(r -> r.getStatus() == 409).findFirst().orElseThrow();
        assertThat(JsonPath.<String>read(conflict.getContentAsString(), "$.code")).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(executionAudits(first.request()) + executionAudits(second.request())).isEqualTo(1);
        assertThat(List.of(state(first.request()), state(second.request())))
                .containsExactlyInAnyOrder("APPROVED:1", "PROVISIONED:2");
    }

    @Test
    void concurrentAdminsCannotProvisionTheSameRequestTwice() throws Exception {
        Actor first = adminActor();
        Actor second = adminActor();
        Approval approval = approve(first, actor());
        var result = race(() -> provision(first, approval.request(), UUID.randomUUID(), 1)
                        .andReturn().getResponse().getStatus(),
                () -> provision(second, approval.request(), UUID.randomUUID(), 1)
                        .andReturn().getResponse().getStatus());
        assertThat(result).containsExactlyInAnyOrder(201, 409);
        assertThat(executionAudits(approval.request())).isEqualTo(1);
    }

    @Test
    void invalidationCommitsOnceAndAllowsNewRequestWhenEligibilityReturns() throws Exception {
        Actor platform = adminActor();
        Actor requester = actor();
        Approval pending = approve(platform, requester);
        UUID key = UUID.randomUUID();
        setIdentity(requester, "DISABLED");
        provision(platform, pending.request(), key, 0).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PROVISIONING_REQUEST_VERSION_CONFLICT"));
        assertThat(state(pending.request())).isEqualTo("APPROVED:1");
        provision(platform, pending.request(), key, 1).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PROVISIONING_REQUEST_APPROVAL_INVALIDATED"));
        assertThat(state(pending.request())).isEqualTo("INVALIDATED:2");
        assertThat(admin().queryForObject("""
                SELECT count(*) FROM identity.tenant_provisioning_receipts
                WHERE request_id=? AND outcome='INVALIDATED' AND tenant_id IS NULL
                """, Integer.class, pending.request())).isEqualTo(1);

        setIdentity(requester, "ACTIVE");
        provision(platform, pending.request(), key, 1).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PROVISIONING_REQUEST_APPROVAL_INVALIDATED"));
        assertThat(executionAudits(pending.request())).isEqualTo(1);
        assertThat(membershipCount(requester)).isZero();
        approveReplay(platform, pending).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("APPROVED"));
        assertThat(submit(requester)).isNotEqualTo(pending.request());
        mvc.perform(get("/api/v1/platform/tenant-provisioning-requests").param("status","INVALIDATED")
                        .header("Authorization", platform.bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].status").value("INVALIDATED"));
        revoke(platform);
        provision(platform, pending.request(), key, 1).andExpect(status().isForbidden());
    }

    @Test
    void rejectsIneligibleApprovalsWithoutChangingOriginalDecision() throws Exception {
        Actor admin = adminActor();
        Actor promoted = actor();
        Approval approvedPromotion = approve(admin, promoted);
        grantPlatform(promoted);
        provision(admin, approvedPromotion.request(), UUID.randomUUID(), 1).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PROVISIONING_REQUEST_APPROVAL_INVALIDATED"));
        assertThat(membershipCount(promoted)).isZero();

        Actor joined = actor();
        Approval approvedJoin = approve(admin, joined);
        UUID tenant = UUID.randomUUID();
        admin().update("INSERT INTO identity.tenants(tenant_id,name) VALUES (?,?)", tenant, "Existing association");
        try (var db = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            db.setAutoCommit(false);
            try (var insert = db.prepareStatement("INSERT INTO identity.tenant_memberships(tenant_id,identity_id) VALUES (?,?)")) {
                insert.setObject(1, tenant);
                insert.setObject(2, joined.id());
                insert.executeUpdate();
            }
            var result = executor.submit(() -> provision(admin, approvedJoin.request(), UUID.randomUUID(), 1)
                    .andReturn().getResponse());
            try {
                awaitProvisionLock();
            } finally {
                db.commit();
            }
            var denied = result.get(8, TimeUnit.SECONDS);
            assertThat(denied.getStatus()).isEqualTo(409);
            assertThat(JsonPath.<String>read(denied.getContentAsString(), "$.code"))
                    .isEqualTo("PROVISIONING_REQUEST_APPROVAL_INVALIDATED");
        }
        assertThat(membershipCount(joined)).isEqualTo(1);
        assertThat(state(approvedJoin.request())).isEqualTo("INVALIDATED:2");
    }

    @Test
    void missingApprovalAndUnauthorizedActorsNeverInvalidate() throws Exception {
        Actor admin = adminActor();
        Actor requester = actor();
        UUID id = submit(requester);
        provision(requester, id, UUID.randomUUID(), 0).andExpect(status().isForbidden());
        provision(admin, id, UUID.randomUUID(), 0).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PROVISIONING_REQUEST_NOT_APPROVED"));
        admin().update("UPDATE identity.tenant_provisioning_requests SET status='APPROVED',row_version=1 WHERE request_id=?", id);
        provision(admin, id, UUID.randomUUID(), 1).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PROVISIONING_REQUEST_APPROVAL_UNVERIFIED"));
        assertThat(state(id)).isEqualTo("APPROVED:1");
        assertThat(executionAudits(id)).isZero();
    }

    @Test
    void rowLockRechecksRevokedAuthorityAndKeepsApproval() throws Exception {
        Actor platform = adminActor();
        Approval approved = approve(platform, actor());
        try (var db = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            db.setAutoCommit(false);
            try (var revoke = db.prepareStatement("""
                    UPDATE identity.platform_role_assignments SET status='REVOKED',ended_at=CURRENT_TIMESTAMP WHERE identity_id=?
                    """)) {
                revoke.setObject(1, platform.id());
                revoke.executeUpdate();
            }
            var result = executor.submit(() -> provision(platform, approved.request(), UUID.randomUUID(), 1)
                    .andReturn().getResponse().getStatus());
            try {
                awaitProvisionLock();
            } finally {
                db.commit();
            }
            assertThat(result.get(8, TimeUnit.SECONDS)).isEqualTo(403);
        }
        assertThat(state(approved.request())).isEqualTo("APPROVED:1");
        assertThat(executionAudits(approved.request())).isZero();
    }

    @Test
    void rollsBackAfterEveryWriteAndRejectsIncompleteOrForgedWriter() throws Exception {
        Actor platform = adminActor();
        Actor requester = actor();
        Approval pending = approve(platform, requester);
        JdbcTemplate admin = admin();
        int tenantCount = admin.queryForObject("SELECT count(*) FROM identity.tenants", Integer.class);
        admin.execute("""
                CREATE FUNCTION identity.fail_provisioning_test() RETURNS trigger LANGUAGE plpgsql AS
                $$ BEGIN RAISE EXCEPTION 'injected provisioning failure'; END $$
                """);
        try {
            for (var step : List.of("tenant_provisioning_receipts:INSERT", "tenants:INSERT",
                    "tenant_memberships:INSERT", "tenant_role_assignments:INSERT",
                    "tenant_provisioning_requests:UPDATE", "tenant_provisioning_receipts:UPDATE",
                    "tenant_provisioning_request_audit:INSERT")) {
                String[] value = step.split(":");
                admin.execute("CREATE TRIGGER abort_test_write AFTER " + value[1] + " ON identity." + value[0]
                        + " FOR EACH ROW EXECUTE FUNCTION identity.fail_provisioning_test()");
                try {
                    provision(platform, pending.request(), UUID.randomUUID(), 1).andExpect(status().is5xxServerError());
                    assertThat(state(pending.request())).isEqualTo("APPROVED:1");
                    assertThat(admin.queryForObject("SELECT count(*) FROM identity.tenants", Integer.class)).isEqualTo(tenantCount);
                    assertThat(membershipCount(requester)).isZero();
                    assertThat(executionAudits(pending.request())).isZero();
                    assertThat(admin.queryForObject("SELECT count(*) FROM identity.tenant_provisioning_receipts WHERE request_id=?",
                            Integer.class, pending.request())).isZero();
                } finally {
                    admin.execute("DROP TRIGGER abort_test_write ON identity." + value[0]);
                }
            }
        } finally {
            admin.execute("DROP FUNCTION identity.fail_provisioning_test()");
        }
        assertThatThrownBy(() -> context.writeForIdentity(platform.id(), () -> runtime.queryForObject("""
                SELECT outcome FROM identity.prepare_http_tenant_provisioning(?, ?, 1::bigint, 'incomplete-test')
                """, String.class, pending.request(), UUID.randomUUID()))).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> context.writeForIdentity(platform.id(), () -> {
            UUID fake = UUID.randomUUID();
            runtime.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, fake.toString());
            runtime.execute("SET LOCAL ROLE ld_s01_platform_provision_writer");
            return runtime.update("INSERT INTO identity.tenants (tenant_id,name) VALUES (?,'forged')", fake);
        })).isInstanceOf(RuntimeException.class);
        assertThat(runtime.queryForObject("SELECT current_user", String.class)).isEqualTo("ld_s01_app");
        assertThat(runtime.queryForObject("SELECT nullif(current_setting('app.tenant_id', true),'')", String.class)).isNull();
        assertThat(executionAudits(pending.request())).isZero();
        assertThat(membershipCount(requester)).isZero();
        assertThat(state(pending.request())).isEqualTo("APPROVED:1");
    }

    @Test
    void upgradesV15WithLeastPrivilegeAndStrictRuntimeContract() throws Exception {
        assertThat(state(UPGRADABLE_REQUEST)).isEqualTo("PENDING:0");
        assertThat(admin().queryForObject("""
                SELECT installed_by FROM identity.flyway_schema_history WHERE version='16' AND success
                """, String.class)).isEqualTo("ld_s01_migrator");
        assertThat(admin().queryForObject("""
                SELECT relforcerowsecurity FROM pg_class WHERE oid='identity.tenant_provisioning_receipts'::regclass
                """, Boolean.class)).isTrue();
        assertThat(admin().queryForObject("""
                SELECT count(*) FROM pg_roles WHERE rolname = 'ld_s01_platform_provision_writer'
                    AND NOT (rolcanlogin OR rolbypassrls OR rolsuper)
                """, Integer.class)).isEqualTo(1);
        assertThat(admin().queryForList("""
                SELECT has_any_column_privilege(role_name,'identity.tenants','INSERT') FROM
                    (VALUES ('ld_s01_app'),('ld_s01_http_writer')) roles(role_name)
                """, Boolean.class)).containsOnly(false);
        assertThat(admin().queryForObject("""
                SELECT has_any_column_privilege('ld_s01_platform_provision_writer','identity.tenants','UPDATE')
                """, Boolean.class)).isFalse();
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/platform/tenants'].post.operationId").value("api015_post"))
                .andExpect(jsonPath("$.paths['/api/v1/platform/tenants'].post.responses['201']"
                        + ".headers['Cache-Control'].schema.enum[0]").value("no-store"))
                .andExpect(jsonPath("$.components.schemas.PlatformTenantProvisionedView"
                        + ".properties.tenantStatus.enum[0]").value("ACTIVE"));
    }

    private void awaitProvisionLock() throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < end) {
            if (Boolean.TRUE.equals(admin().queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE usename='ld_s01_app'
                        AND wait_event_type='Lock' AND query LIKE '%prepare_http_tenant_provisioning%')
                    """, Boolean.class))) return;
            Thread.sleep(25);
        }
        throw new AssertionError("Provisioning did not wait for the concurrent change");
    }

    private <T> List<T> race(Callable<T> first, Callable<T> second) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var barrier = new CyclicBarrier(2);
            var a = executor.submit(() -> { barrier.await(5, TimeUnit.SECONDS); return first.call(); });
            var b = executor.submit(() -> { barrier.await(5, TimeUnit.SECONDS); return second.call(); });
            return List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
        }
    }

    private ResultActions provision(Actor actor, UUID request, UUID key, long version) throws Exception {
        return mvc.perform(post(PROVISION).header("Authorization", actor.bearer()).header("Idempotency-Key", key)
                .contentType(APPLICATION_JSON).content("""
                        {"approvedProvisionRequestId":"%s","expectedVersion":%d}
                        """.formatted(request, version)));
    }

    private Approval approve(Actor admin, Actor requester) throws Exception {
        Approval approval = new Approval(submit(requester), UUID.randomUUID());
        approveReplay(admin, approval).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("APPROVED"));
        return approval;
    }

    private ResultActions approveReplay(Actor actor, Approval request) throws Exception {
        return mvc.perform(post(DECISIONS, request.request()).header("Authorization", actor.bearer())
                .header("Idempotency-Key", request.key()).contentType(APPLICATION_JSON)
                .content("{\"decision\":\"APPROVE\",\"reason\":\"Approved by Platform review\",\"expectedVersion\":0}"));
    }

    private UUID submit(Actor requester) throws Exception {
        var response = mvc.perform(post(OWN).header("Authorization", requester.bearer())
                        .header("Idempotency-Key", UUID.randomUUID()).contentType(APPLICATION_JSON)
                        .content("{\"organizationName\":\"Provisioned organization\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse();
        return id(response.getContentAsString(), "$.data.requestId");
    }

    private Actor actor() {
        UUID id = registration.registerLocal("liv192-" + UUID.randomUUID() + "@example.test", "Secure-Password192!");
        return new Actor(id, "Bearer " + jwt.issue(id));
    }

    private Actor adminActor() {
        Actor result = actor();
        grantPlatform(result);
        return result;
    }

    private void grantPlatform(Actor actor) {
        admin().update("INSERT INTO identity.platform_role_assignments(identity_id, role_code) VALUES (?, 'PLATFORM_ADMIN')",
                actor.id());
    }

    private void revoke(Actor actor) {
        admin().update("UPDATE identity.platform_role_assignments SET status='REVOKED',ended_at=CURRENT_TIMESTAMP WHERE identity_id=?",
                actor.id());
    }

    private void setIdentity(Actor actor, String status) {
        admin().update("UPDATE identity.identities SET status=? WHERE identity_id=?", status, actor.id());
    }

    private int membershipCount(Actor actor) {
        return admin().queryForObject("SELECT count(*) FROM identity.tenant_memberships WHERE identity_id=?", Integer.class, actor.id());
    }

    private int executionAudits(UUID request) {
        return admin().queryForObject("""
                SELECT count(*) FROM identity.tenant_provisioning_request_audit
                WHERE request_id=? AND action IN ('TENANT_PROVISIONED','APPROVAL_INVALIDATED')
                """, Integer.class, request);
    }

    private String state(UUID request) {
        return admin().queryForObject("SELECT status || ':' || row_version FROM identity.tenant_provisioning_requests WHERE request_id=?",
                String.class, request);
    }

    private static UUID id(String json, String path) {
        return UUID.fromString(JsonPath.read(json, path));
    }

    private static JdbcTemplate admin() {
        return new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword()));
    }

    private static Path pem(String type, byte[] encoded) throws Exception {
        Path path = Files.createTempFile("liv192-test-jwt-", ".pem");
        path.toFile().deleteOnExit();
        Files.writeString(path, "-----BEGIN " + type + "-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(encoded)
                + "\n-----END " + type + "-----\n");
        return path;
    }

    private record Actor(UUID id, String bearer) {}
    private record Approval(UUID request, UUID key) {}
}
