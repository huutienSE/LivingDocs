package com.livingdocs.identity;

import com.jayway.jsonpath.JsonPath;
import com.livingdocs.identity.exception.SessionException;
import com.livingdocs.identity.security.JwtTokenIssuer;
import com.livingdocs.identity.service.LoginService;
import com.livingdocs.identity.service.RegistrationService;
import com.livingdocs.identity.service.RepositoryBindingClient;
import com.livingdocs.identity.service.SessionLifecycleService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.ResultMatcher;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("db")
@Testcontainers
class PlatformAdministrationIntegrationTest {
    private static final String ROOT = "/api/v1/platform";
    private static final String CONTEXT = "/api/v1/users/me/access-context";
    private static final String PASSWORD = "Secure-Password194!";
    private static final String MIGRATOR_PASSWORD = "test_migrator_password";
    private static final UUID LEGACY_ADMIN = UUID.randomUUID();
    private static final UUID LEGACY_TENANT = UUID.randomUUID();

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("livingdocs").withUsername("postgres").withPassword("postgres")
            .withInitScript("s01-test-schema.sql");

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8.2-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) throws Exception {
        var db = admin();
        db.execute("CREATE ROLE ld_s01_migrator LOGIN NOBYPASSRLS PASSWORD '" + MIGRATOR_PASSWORD + "'");
        db.execute("ALTER SCHEMA identity OWNER TO ld_s01_migrator");
        Flyway.configure().dataSource(DB.getJdbcUrl(), "ld_s01_migrator", MIGRATOR_PASSWORD)
                .schemas("identity").locations("classpath:db/migration").target("16").load().migrate();
        db.update("INSERT INTO identity.identities(identity_id,email) VALUES(?,'legacy-mixed@example.test')", LEGACY_ADMIN);
        db.update("INSERT INTO identity.tenants(tenant_id,name) VALUES(?,'Legacy tenant from V16')", LEGACY_TENANT);
        db.update("INSERT INTO identity.tenant_memberships(tenant_id,identity_id) VALUES(?,?)", LEGACY_TENANT, LEGACY_ADMIN);
        db.update("INSERT INTO identity.platform_role_assignments(identity_id,role_code) VALUES(?,'PLATFORM_ADMIN')", LEGACY_ADMIN);
        Path pepper = Files.createTempFile("liv194-login-pepper-", ".txt");
        pepper.toFile().deleteOnExit();
        Files.writeString(pepper, UUID.randomUUID() + "-" + UUID.randomUUID());
        properties.add("livingdocs.security.login.rate-limit.pepper-path", pepper::toString);
        properties.add("spring.data.redis.host", REDIS::getHost);
        properties.add("spring.data.redis.port", REDIS::getFirstMappedPort);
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
    @Autowired SessionLifecycleService sessions;
    @Autowired LoginService login;
    @MockitoBean RepositoryBindingClient binding;

    @Test
    void upgradesAsNamedMigratorAndPreservesLegacyMixedAuthority() throws Exception {
        assertThat(admin().queryForObject("""
                SELECT installed_by FROM identity.flyway_schema_history WHERE version='17' AND success
                """, String.class)).isEqualTo("ld_s01_migrator");
        mvc.perform(get(CONTEXT).header("Authorization", bearer(LEGACY_ADMIN, 0)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.tenantId").value(LEGACY_TENANT.toString()))
                .andExpect(jsonPath("$.data.platformAuthority.roles[0]").value("PLATFORM_ADMIN"))
                .andExpect(jsonPath("$.data.tenantPermissions").isEmpty());
        assertThat(admin().queryForObject("""
                SELECT NOT has_any_column_privilege('ld_s01_app','identity.identities','UPDATE')
                    AND NOT has_any_column_privilege('ld_s01_app','identity.tenants','UPDATE')
                    AND NOT has_any_column_privilege('ld_s01_app','identity.platform_role_assignments','INSERT')
                    AND NOT has_table_privilege('ld_s01_app','identity.platform_authorization_audit','SELECT')
                    AND NOT EXISTS (
                        SELECT 1 FROM pg_proc p CROSS JOIN LATERAL aclexplode(p.proacl) a
                        WHERE p.oid='identity.platform_overview(bigint)'::regprocedure AND a.grantee=0
                          AND a.privilege_type='EXECUTE')
                """, Boolean.class)).isTrue();
    }

    @Test
    void suspendedLegacyTenantKeepsItsIdentityInPlatformOnlyContext() throws Exception {
        var db = admin();
        db.update("UPDATE identity.tenants SET status='SUSPENDED' WHERE tenant_id=?", LEGACY_TENANT);
        try {
            mvc.perform(get(CONTEXT).header("Authorization", "Bearer " + jwt.issue(LEGACY_ADMIN)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.tenantId").value(LEGACY_TENANT.toString()))
                    .andExpect(jsonPath("$.data.platformAuthority.roles[0]").value("PLATFORM_ADMIN"))
                    .andExpect(jsonPath("$.data.tenantRoles").isEmpty())
                    .andExpect(jsonPath("$.data.workspaceGrants").isEmpty());
        } finally {
            db.update("UPDATE identity.tenants SET status='ACTIVE' WHERE tenant_id=?", LEGACY_TENANT);
        }
    }

    @Test
    void directoriesEnforcePermissionsMinimizeDataAndPaginate() throws Exception {
        Actor platform = platformAdmin();
        Actor user = actor();
        mvc.perform(get(ROOT + "/overview")).andExpect(status().isUnauthorized());
        mvc.perform(get(ROOT + "/overview").header("Authorization", user.bearer()))
                .andExpect(status().isForbidden());
        mvc.perform(get(ROOT + "/overview").header("Authorization", platform.bearer()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.effectivePlatformAdmins").isNumber());
        mvc.perform(get(ROOT + "/identities").param("email", user.email().toUpperCase(java.util.Locale.ROOT))
                        .header("Authorization", platform.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].email").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].emailMasked").isString());
        mvc.perform(get(ROOT + "/identities/{id}", user.id()).header("Authorization", platform.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.email").value(user.email()))
                .andExpect(jsonPath("$.data.passwordHash").doesNotExist());
        String cursor = read(mvc.perform(get(ROOT + "/identities").param("size", "1")
                .header("Authorization", platform.bearer())), "$.data.nextCursor");
        mvc.perform(get(ROOT + "/identities").param("size", "1").param("cursor", cursor)
                .header("Authorization", platform.bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1));
        mvc.perform(get(ROOT + "/identities").param("cursor", "bad!")
                .header("Authorization", platform.bearer())).andExpect(status().isBadRequest());
    }

    @Test
    void suspensionKeepsMembershipAndSessionAndBlocksTenantWritesAndAccept() throws Exception {
        Actor platform = platformAdmin();
        Actor owner = actor();
        Actor invitee = actor();
        UUID tenant = provision(platform, owner);
        UUID invitation = invite(tenant, owner, invitee);
        var session = sessions.create(owner.id(), 0);
        long expected = tenantVersion(tenant, platform);
        String route = ROOT + "/tenants/" + tenant + "/status";
        String suspension = tenantStatus("SUSPENDED", expected);
        change(platform, route, suspension).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUSPENDED"));
        change(platform, route, suspension).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STALE_VERSION"));
        change(platform, route, tenantStatus("SUSPENDED", expected + 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authzRevision").value(expected + 1));
        assertThat(auditCount("TENANT_SUSPENDED", "target_tenant_id", tenant)).isEqualTo(1);
        mvc.perform(get(CONTEXT).header("Authorization", owner.bearer()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("TENANT_INACTIVE"));
        mvc.perform(post("/api/v1/tenants/{id}/workspaces", tenant).header("Authorization", owner.bearer())
                        .header("Idempotency-Key", UUID.randomUUID()).contentType(APPLICATION_JSON)
                        .content("{\"name\":\"Blocked while suspended\"}"))
                .andExpect(status().isForbidden());
        accept(invitation, invitee).andExpect(status().isForbidden());
        assertThat(sessions.refresh(session.refreshToken(), session.csrfToken()).identityId()).isEqualTo(owner.id());
        assertThat(admin().queryForObject("SELECT status FROM identity.tenant_memberships WHERE identity_id=?",
                String.class, owner.id())).isEqualTo("ACTIVE");
        change(platform, route, tenantStatus("ACTIVE", expected + 1)).andExpect(status().isOk());
        accept(invitation, invitee).andExpect(status().isOk());
        mvc.perform(get(CONTEXT).header("Authorization", owner.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.tenantRoles[0]").value("TENANT_OWNER"));
    }

    @Test
    void disablesAtomicallyAndDoesNotUpgradeAnOldAuthenticatedResult() throws Exception {
        Actor platform = platformAdmin();
        Actor target = actor();
        var authenticated = login.verifyCredentials(target.email(), PASSWORD);
        var sessionOne = sessions.create(target.id(), authenticated.authnVersion());
        sessions.create(target.id(), authenticated.authnVersion());
        var refreshBeforeDisable = sessions.refresh(sessionOne.refreshToken(), sessionOne.csrfToken());
        change(platform, identityStatusRoute(target), identityStatus("DISABLED", 0)).andExpect(status().isOk());
        assertThat(admin().queryForObject("""
                SELECT count(*) FROM identity.refresh_sessions WHERE identity_id=? AND revoked_at IS NOT NULL
                """,Integer.class,target.id())).isEqualTo(2);
        change(platform, identityStatusRoute(target), identityStatus("DISABLED", 1)).andExpect(status().isOk());
        assertThat(auditCount("IDENTITY_DISABLED", "target_identity_id", target.id())).isEqualTo(1);
        change(platform, identityStatusRoute(target), identityStatus("ACTIVE", 1)).andExpect(status().isOk());
        assertThatThrownBy(() -> sessions.refresh(refreshBeforeDisable.refreshToken(), sessionOne.csrfToken()))
                .isInstanceOf(SessionException.class);
        assertThatThrownBy(() -> sessions.create(target.id(), authenticated.authnVersion()))
                .isInstanceOf(SessionException.class);
        for (long epoch : List.of(authenticated.authnVersion(), refreshBeforeDisable.authnVersion())) {
            mvc.perform(get(CONTEXT).header("Authorization", bearer(target.id(), epoch)))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("ACCESS_TOKEN_REVOKED"));
        }
        var newLogin = login.verifyCredentials(target.email(), PASSWORD);
        assertThat(newLogin.authnVersion()).isEqualTo(1);
        mvc.perform(get(CONTEXT).header("Authorization", bearer(target.id(), newLogin.authnVersion())))
                .andExpect(status().isOk());
    }

    @Test
    void disableAndConcurrentRefreshLeaveNoSurvivingSessionOrUsableOldEpoch() throws Exception {
        Actor platform = platformAdmin();
        Actor target = actor();
        var session = sessions.create(target.id(), 0);
        List<Integer> results = race(() -> {
            try {
                assertThat(sessions.refresh(session.refreshToken(), session.csrfToken()).authnVersion()).isZero();
                return 200;
            } catch (SessionException ex) {
                return 401;
            }
        }, () -> change(platform, identityStatusRoute(target), identityStatus("DISABLED", 0))
                .andReturn().getResponse().getStatus());
        assertThat(results.get(0)).isIn(200, 401);
        assertThat(results.get(1)).isEqualTo(200);
        change(platform, identityStatusRoute(target), identityStatus("ACTIVE", 1)).andExpect(status().isOk());
        assertThat(admin().queryForObject("""
                SELECT count(*) FROM identity.refresh_sessions WHERE identity_id=? AND revoked_at IS NULL
                """, Integer.class,target.id())).isZero();
        mvc.perform(get(CONTEXT).header("Authorization", target.bearer())).andExpect(status().isUnauthorized());
    }

    @Test
    void ownerContinuityUsesEligibleRemainingOwnersEvenAcrossConcurrentMutations() throws Exception {
        Actor platform = platformAdmin();
        Actor primary = actor();
        Actor secondary = actor();
        UUID tenant = provision(platform, primary);
        UUID secondMembership = addOwner(tenant, secondary);
        assertThat(race(() -> change(platform, identityStatusRoute(primary), identityStatus("DISABLED", 0))
                        .andReturn().getResponse().getStatus(),
                () -> mvc.perform(delete("/api/v1/tenants/{id}/memberships/{membership}", tenant, secondMembership)
                                .header("Authorization", primary.bearer()))
                        .andReturn().getResponse().getStatus()))
                .satisfies(outcomes -> assertThat(outcomes.stream().filter(code -> code >= 200 && code < 300)).hasSize(1));
        long eligible = admin().queryForObject("""
                SELECT count(*) FROM identity.tenant_memberships m JOIN identity.tenant_role_assignments a
                    ON a.tenant_membership_id=m.membership_id AND a.tenant_id=m.tenant_id
                JOIN identity.identities i ON i.identity_id=m.identity_id
                WHERE m.tenant_id=? AND m.status='ACTIVE' AND a.status='ACTIVE'
                    AND a.role_code='TENANT_OWNER' AND i.status='ACTIVE'
                """, Long.class, tenant);
        assertThat(eligible).isEqualTo(1);

        Actor enabledOwner = actor();
        Actor otherOwner = actor();
        UUID otherTenant = provision(platform, enabledOwner);
        UUID otherMembership = addOwner(otherTenant, otherOwner);
        change(platform, identityStatusRoute(otherOwner), identityStatus("DISABLED", 0)).andExpect(status().isOk());
        mvc.perform(delete("/api/v1/tenants/{tenant}/memberships/{member}", otherTenant, otherMembership)
                .header("Authorization", enabledOwner.bearer())).andExpect(status().isNoContent());
        change(platform, ROOT + "/tenants/" + otherTenant + "/status",
                tenantStatus("SUSPENDED", tenantVersion(otherTenant, platform))).andExpect(status().isOk());
        change(platform, identityStatusRoute(enabledOwner), identityStatus("DISABLED", 0))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("LAST_ELIGIBLE_TENANT_OWNER"));
    }

    @Test
    void platformAssignmentAndInvitationAdmissionSerializeOnTheIdentity() throws Exception {
        Actor platform = platformAdmin();
        Actor owner = actor();
        Actor candidate = actor();
        UUID invitation = invite(provision(platform, owner), owner, candidate);
        String route = ROOT + "/identities/" + candidate.id() + "/platform-admin";
        var results = race(() -> change(platform, route, assignment(true, 0)).andReturn().getResponse().getStatus(),
                () -> accept(invitation, candidate).andReturn().getResponse().getStatus());
        assertThat(results).containsExactlyInAnyOrder(200, 409);
        if (results.getFirst() == 200) {
            mvc.perform(get(ROOT + "/overview").header("Authorization", candidate.bearer())).andExpect(status().isOk());
            change(candidate, route, assignment(false, 1)).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("PLATFORM_SELF_ACTION_FORBIDDEN"));
            change(platform, identityStatusRoute(candidate), identityStatus("DISABLED", 1))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PLATFORM_ADMIN_REVOCATION_REQUIRED"));
            change(platform, route, assignment(false, 1)).andExpect(status().isOk());
            mvc.perform(get(ROOT + "/overview").header("Authorization", candidate.bearer())).andExpect(status().isForbidden());
            accept(invitation, candidate).andExpect(status().isOk());
        }
    }

    @Test
    void concurrentAdminRevokesPreserveContinuityAndRegrantGetsNewAssignment() throws Exception {
        Actor original = platformAdmin();
        Actor first = actor();
        Actor second = actor();
        String firstPath = ROOT + "/identities/" + first.id() + "/platform-admin";
        String secondPath = ROOT + "/identities/" + second.id() + "/platform-admin";
        change(original, firstPath, assignment(true, 0)).andExpect(status().isOk());
        change(original, secondPath, assignment(true, 0)).andExpect(status().isOk());
        List<Integer> result = race(() -> change(first, secondPath, assignment(false, 1)).andReturn().getResponse().getStatus(),
                () -> change(second, firstPath, assignment(false, 1)).andReturn().getResponse().getStatus());
        assertThat(result).containsExactlyInAnyOrder(200, 403);
        Actor revoked = result.getFirst() == 200 ? second : first;
        String path = result.getFirst() == 200 ? secondPath : firstPath;
        change(original, path, assignment(true, 2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(3));
        assertThat(admin().queryForObject("""
                SELECT count(*) FROM identity.platform_role_assignments WHERE identity_id=? AND role_code='PLATFORM_ADMIN'
                """, Integer.class, revoked.id())).isEqualTo(2);
    }

    @Test
    void assignmentAndApprovedProvisioningCannotCreateMixedAuthority() throws Exception {
        Actor decidingAdmin = platformAdmin();
        Actor assigningAdmin = platformAdmin();
        Actor requester = actor();
        UUID request = approve(decidingAdmin, requester);
        var outcomes = race(
                () -> executeProvision(decidingAdmin, request).andReturn().getResponse().getStatus(),
                () -> change(assigningAdmin, ROOT + "/identities/" + requester.id() + "/platform-admin", assignment(true, 0))
                        .andReturn().getResponse().getStatus());
        assertThat(outcomes).isIn(List.of(409, 200), List.of(201, 409));
        assertThat(admin().queryForObject("""
                SELECT (SELECT count(*) FROM identity.tenant_memberships WHERE identity_id=? AND status='ACTIVE')
                     + (SELECT count(*) FROM identity.platform_role_assignments WHERE identity_id=? AND status='ACTIVE')
                """, Long.class, requester.id(), requester.id())).isEqualTo(1);
    }

    @Test
    void authoritySnapshotDoesNotReturnGrantsWhenTenantSuspendsDuringBindingLookup() throws Exception {
        Actor platform = platformAdmin();
        Actor owner = actor();
        UUID tenant = provision(platform, owner);
        UUID workspace = UUID.randomUUID();
        UUID workspaceMember = UUID.randomUUID();
        UUID repository = UUID.randomUUID();
        var db = admin();
        db.update("INSERT INTO identity.workspaces(workspace_id,tenant_id,name) VALUES(?,?,'Snapshot race')",
                workspace,tenant);
        db.update("""
                INSERT INTO identity.workspace_memberships(workspace_membership_id,tenant_id,workspace_id,tenant_membership_id,identity_id)
                SELECT ?,tenant_id,?,membership_id,identity_id FROM identity.tenant_memberships WHERE identity_id=?
                """,workspaceMember,workspace,owner.id());
        db.update("""
                INSERT INTO identity.workspace_role_assignments(tenant_id,workspace_id,workspace_membership_id,role_code)
                VALUES(?,?,?,'MANAGER')
                """,tenant,workspace,workspaceMember);
        db.update("""
                INSERT INTO identity.repository_grants(tenant_id,workspace_id,workspace_membership_id,repository_connection_id,
                    provenance,operator_identity_id,verification_status,verification_source,verified_at,verified_binding_revision)
                VALUES(?,?,?,?,'Snapshot race',?,'VERIFIED','S02',now(),1)
                """,tenant,workspace,workspaceMember,repository,owner.id());
        when(binding.lookup(tenant,workspace,repository)).thenAnswer(invocation -> {
            db.update("UPDATE identity.tenants SET status='SUSPENDED' WHERE tenant_id=?", tenant);
            return new RepositoryBindingClient.BindingEvidence(tenant,workspace,repository,"ACTIVE",1,java.time.Instant.now());
        });
        mvc.perform(get(CONTEXT).header("Authorization", owner.bearer()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("TENANT_INACTIVE"));
    }

    @Test
    void auditFailureRollsBackIdentityStatusEpochAndSessionRevocation() throws Exception {
        Actor platform = platformAdmin();
        Actor target = actor();
        var session = sessions.create(target.id(), 0);
        var db = admin();
        db.execute("""
                CREATE FUNCTION identity.fail_admin_audit_fixture() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.action='IDENTITY_DISABLED' THEN RAISE EXCEPTION 'Fixture triggered rollback'; END IF;
                    RETURN NEW;
                END $$;
                CREATE TRIGGER fail_admin_audit_fixture BEFORE INSERT ON identity.platform_authorization_audit
                FOR EACH ROW EXECUTE FUNCTION identity.fail_admin_audit_fixture();
                """);
        try {
            change(platform, identityStatusRoute(target), identityStatus("DISABLED", 0))
                    .andExpect(status().isServiceUnavailable());
        } finally {
            db.execute("DROP TRIGGER fail_admin_audit_fixture ON identity.platform_authorization_audit");
            db.execute("DROP FUNCTION identity.fail_admin_audit_fixture()");
        }
        assertThat(db.queryForObject("""
                SELECT status || ':' || authn_version || ':' || admin_version
                FROM identity.identities WHERE identity_id=?
                """,String.class,target.id())).isEqualTo("ACTIVE:0:0");
        assertThat(sessions.refresh(session.refreshToken(), session.csrfToken()).authnVersion()).isZero();
        assertThat(auditCount("IDENTITY_DISABLED","target_identity_id",target.id())).isZero();
    }

    @Test
    void auditCursorSeparatesSourcesEvenAtTheSameTimeAndId() throws Exception {
        Actor platform = platformAdmin();
        Actor owner = actor();
        UUID tenant = provision(platform, owner);
        UUID id = UUID.randomUUID();
        var sameTime = java.time.OffsetDateTime.parse("2026-01-01T00:00:00Z");
        admin().update("""
                INSERT INTO identity.platform_authorization_audit
                (audit_id,authz_revision,actor_identity_id,db_actor_name,action,target_tenant_id,reason,occurred_at)
                VALUES (?,1,?,'fixture','TENANT_SUSPENDED',?,'Audit cursor fixture',?)
                """,id,platform.id(),tenant,sameTime);
        UUID request = admin().queryForObject("""
                SELECT request_id FROM identity.tenant_provisioning_requests WHERE requester_identity_id=?
                """, UUID.class, owner.id());
        admin().update("""
                UPDATE identity.tenant_provisioning_request_audit SET audit_id=?,occurred_at=?
                WHERE request_id=? AND action='TENANT_PROVISIONED'
                """,id,sameTime,request);
        String cursor = read(audit(platform,null).andExpect(jsonPath("$.data.items[0].source").value("PROVISIONING_REQUEST")),
                "$.data.nextCursor");
        audit(platform,cursor).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].source").value("PLATFORM_AUTHORITY"))
                .andExpect(jsonPath("$.data.items[0].auditId").value(id.toString()));
    }

    private ResultActions audit(Actor platform, String cursor) throws Exception {
        var req = get(ROOT + "/s01/audit-events").header("Authorization", platform.bearer())
                .param("size","1").param("from","2025-12-31T00:00:00Z").param("to","2026-01-02T00:00:00Z");
        if (cursor != null) req.param("cursor",cursor);
        return mvc.perform(req);
    }

    private UUID provision(Actor platform, Actor requester) throws Exception {
        return UUID.fromString(read(executeProvision(platform, approve(platform, requester)),
                "$.data.tenantId", status().isCreated()));
    }

    private UUID approve(Actor platform, Actor requester) throws Exception {
        UUID request = UUID.fromString(read(mvc.perform(post("/api/v1/tenant-provisioning-requests")
                        .header("Authorization", requester.bearer()).header("Idempotency-Key", UUID.randomUUID())
                        .contentType(APPLICATION_JSON).content("{\"organizationName\":\"LIV-194 tenant\"}")),
                "$.data.requestId", status().isCreated()));
        mvc.perform(post(ROOT + "/tenant-provisioning-requests/{id}/decisions", request)
                        .header("Authorization", platform.bearer()).header("Idempotency-Key", UUID.randomUUID())
                        .contentType(APPLICATION_JSON).content("""
                        {"decision":"APPROVE","reason":"Approve test provisioning","expectedVersion":0}
                        """)).andExpect(status().isOk());
        return request;
    }

    private ResultActions executeProvision(Actor platform, UUID approvedRequest) throws Exception {
        return mvc.perform(post(ROOT + "/tenants").header("Authorization", platform.bearer())
                .header("Idempotency-Key", UUID.randomUUID()).contentType(APPLICATION_JSON)
                .content("""
                    {"approvedProvisionRequestId":"%s","expectedVersion":1}
                    """.formatted(approvedRequest)));
    }

    private UUID invite(UUID tenant, Actor owner, Actor invitee) throws Exception {
        mvc.perform(post("/api/v1/tenants/{id}/invitations", tenant).header("Authorization", owner.bearer())
                .contentType(APPLICATION_JSON).content("{\"email\":\"" + invitee.email() + "\"}"))
                .andExpect(status().isAccepted());
        return UUID.fromString(read(mvc.perform(get("/api/v1/users/me/tenant-invitations")
                        .header("Authorization", invitee.bearer())),
                "$.data[0].invitationId"));
    }

    private ResultActions accept(UUID id, Actor invitee) throws Exception {
        return mvc.perform(post("/api/v1/users/me/tenant-invitations/{id}/accept", id)
                .header("Authorization", invitee.bearer()));
    }

    private long tenantVersion(UUID id, Actor platform) throws Exception {
        var result = mvc.perform(get(ROOT + "/tenants/{id}",id).header("Authorization", platform.bearer()))
                .andExpect(status().isOk()).andReturn();
        return ((Number) JsonPath.read(result.getResponse().getContentAsString(),"$.data.authzRevision")).longValue();
    }

    private UUID addOwner(UUID tenant, Actor person) {
        UUID membership = UUID.randomUUID();
        admin().update("INSERT INTO identity.tenant_memberships(membership_id,tenant_id,identity_id) VALUES(?,?,?)",
                membership,tenant,person.id());
        admin().update("INSERT INTO identity.tenant_role_assignments(tenant_id,tenant_membership_id,role_code) VALUES(?,?,'TENANT_OWNER')",
                tenant,membership);
        return membership;
    }

    private int auditCount(String action, String column, UUID target) {
        return admin().queryForObject("SELECT count(*) FROM identity.platform_authorization_audit WHERE action=? AND "
                + column + "=?", Integer.class, action, target);
    }

    private ResultActions change(Actor actor, String path, String body) throws Exception {
        return mvc.perform(put(path).header("Authorization", actor.bearer())
                .contentType(APPLICATION_JSON).content(body));
    }

    private String tenantStatus(String status, long expected) {
        return "{\"status\":\"%s\",\"expectedAuthzRevision\":%d,\"reason\":\"Tenant lifecycle acceptance\"}".formatted(status,expected);
    }

    private String identityStatus(String status, long expected) {
        return "{\"status\":\"%s\",\"expectedVersion\":%d,\"reason\":\"Identity lifecycle acceptance\"}".formatted(status,expected);
    }

    private String assignment(boolean assigned, long expected) {
        return "{\"assigned\":%s,\"expectedVersion\":%d,\"reason\":\"Platform assignment acceptance\"}".formatted(assigned,expected);
    }

    private String identityStatusRoute(Actor target) {
        return ROOT + "/identities/" + target.id() + "/status";
    }

    private String read(ResultActions result, String path, ResultMatcher... matchers) throws Exception {
        if (matchers.length == 0) result.andExpect(status().isOk());
        for (var matcher : matchers) result.andExpect(matcher);
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(),path);
    }

    private List<Integer> race(Callable<Integer> first, Callable<Integer> second) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var start = new CyclicBarrier(2);
            var a = executor.submit(() -> { start.await(5,TimeUnit.SECONDS); return first.call(); });
            var b = executor.submit(() -> { start.await(5,TimeUnit.SECONDS); return second.call(); });
            return List.of(a.get(15,TimeUnit.SECONDS), b.get(15,TimeUnit.SECONDS));
        }
    }

    private Actor platformAdmin() {
        Actor actor = actor();
        admin().update("INSERT INTO identity.platform_role_assignments(identity_id,role_code) VALUES(?,'PLATFORM_ADMIN')", actor.id());
        return actor;
    }

    private Actor actor() {
        String email = "liv194-" + UUID.randomUUID() + "@example.test";
        UUID id = registration.registerLocal(email,PASSWORD);
        return new Actor(id,email,bearer(id,0));
    }

    private String bearer(UUID id, long epoch) {
        return "Bearer " + jwt.issue(id,epoch);
    }

    private static JdbcTemplate admin() {
        return new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword()));
    }

    private static Path pem(String type, byte[] encoded) throws Exception {
        Path path = Files.createTempFile("liv194-test-jwt-", ".pem");
        path.toFile().deleteOnExit();
        Files.writeString(path, "-----BEGIN " + type + "-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(encoded)
                + "\n-----END " + type + "-----\n");
        return path;
    }

    private record Actor(UUID id, String email, String bearer) {}
}
