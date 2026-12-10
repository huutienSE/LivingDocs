package com.livingdocs.identity;

import com.jayway.jsonpath.JsonPath;
import com.livingdocs.identity.dto.request.TenantProvisioningRequestCreate;
import com.livingdocs.identity.security.JwtTokenIssuer;
import com.livingdocs.identity.security.TenantContext;
import com.livingdocs.identity.service.RegistrationService;
import com.livingdocs.identity.service.TenantProvisioningRequestService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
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
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.node.JsonNodeFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("db")
@Testcontainers
class TenantProvisioningRequestIntegrationTest {
    private static final String ROOT = "/api/v1/tenant-provisioning-requests";
    private static final String BODY = """
            {"organizationName":" Engineering ","purpose":" Documentation "}
            """;
    private static final String OPEN = "TENANT_PROVISIONING_REQUEST_ALREADY_OPEN";
    private static final String INSERT = """
            INSERT INTO identity.tenant_provisioning_requests
                (requester_identity_id, idempotency_key, request_sha256, organization_name)
            VALUES (?, ?, ?, 'Scope check')
            """;
    private static final String MIGRATOR_PASSWORD = "test_migrator_password";

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("livingdocs").withUsername("postgres").withPassword("postgres")
            .withInitScript("s01-test-schema.sql");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry properties) throws GeneralSecurityException, IOException {
        var admin = admin();
        admin.execute("CREATE ROLE ld_s01_migrator LOGIN NOBYPASSRLS PASSWORD '" + MIGRATOR_PASSWORD + "'");
        admin.execute("ALTER SCHEMA identity OWNER TO ld_s01_migrator");
        Flyway.configure().dataSource(DB.getJdbcUrl(), "ld_s01_migrator", MIGRATOR_PASSWORD)
                .schemas("identity").locations("classpath:db/migration").target("13").load().migrate();
        properties.add("DB_URL", DB::getJdbcUrl);
        properties.add("DB_SCHEMA", () -> "identity");
        properties.add("DB_USERNAME", () -> "ld_s01_app");
        properties.add("DB_PASSWORD", () -> "test_app_password");
        properties.add("FLYWAY_USERNAME", () -> "ld_s01_migrator");
        properties.add("FLYWAY_PASSWORD", () -> MIGRATOR_PASSWORD);

        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var keyPair = generator.generateKeyPair();
        Path privateKey = writePem("PRIVATE KEY", keyPair.getPrivate().getEncoded());
        Path publicKey = writePem("PUBLIC KEY", keyPair.getPublic().getEncoded());
        properties.add("livingdocs.security.jwt.private-key-path", privateKey::toString);
        properties.add("livingdocs.security.jwt.public-key-path", publicKey::toString);
        properties.add("livingdocs.security.jwt.previous-public-key-path", () -> "");
    }

    @Autowired MockMvc mvc;
    @Autowired RegistrationService registration;
    @Autowired JwtTokenIssuer tokens;
    @Autowired TenantContext context;
    @Autowired JdbcTemplate runtime;
    @Autowired TenantProvisioningRequestService service;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void submitsCanonicalDataAndKeepsReplayAndListsPrivate() throws Exception {
        var actor = register();
        var other = register();
        UUID key = UUID.randomUUID();

        UUID id = requestId(submit(actor, key, BODY).andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("TENANT_PROVISIONING_REQUEST_CREATED"))
                .andExpect(jsonPath("$.data.organizationName").value("Engineering"))
                .andExpect(jsonPath("$.data.purpose").value("Documentation"))
                .andExpect(jsonPath("$.data.status").value("PENDING"))
                .andExpect(jsonPath("$.data.createdAt").isString())
                .andExpect(jsonPath("$.data.requesterIdentityId").doesNotExist())
                .andReturn());

        assertThat(requestId(submit(actor, key, """
                {"purpose":"Documentation","organizationName":"Engineering"}
                """).andExpect(status().isOk()).andReturn())).isEqualTo(id);
        submit(actor, key, """
                {"organizationName":"Different"}
                """).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
        submit(actor, UUID.randomUUID(), BODY).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(OPEN));

        own(actor).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("TENANT_PROVISIONING_REQUESTS_LOADED"))
                .andExpect(jsonPath("$.data.items[0].requestId").value(id.toString()))
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.page").value(0)).andExpect(jsonPath("$.data.size").value(20));
        own(other).andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
        submit(other, key, """
                {"organizationName":"Second organization","purpose":"   "}
                """).andExpect(status().isCreated()).andExpect(jsonPath("$.data.purpose").hasJsonPath())
                .andExpect(jsonPath("$.data.purpose").isEmpty());
        assertThat(auditCount(id)).isEqualTo(1L);
        assertThat(admin().queryForObject("""
                SELECT actor_identity_id FROM identity.tenant_provisioning_request_audit WHERE request_id=?
                """, UUID.class, id)).isEqualTo(actor.id());
        assertThat(admin().queryForObject("""
                SELECT count(*) FROM identity.tenant_memberships WHERE identity_id=?
                """, Long.class, actor.id())).isZero();
    }

    @Test
    void validatesTokenBodyKeyAndPagination() throws Exception {
        var actor = register();
        mvc.perform(get(ROOT + "/me")).andExpect(status().isUnauthorized());
        mvc.perform(get(ROOT + "/me").header("Authorization", "Bearer invalid")).andExpect(status().isUnauthorized());
        mvc.perform(post(ROOT).contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isUnauthorized());
        mvc.perform(post(ROOT).header("Authorization", actor.bearer())
                .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isBadRequest());
        mvc.perform(post(ROOT).header("Authorization", actor.bearer()).header("Idempotency-Key", "1-1-1-1-1")
                .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isBadRequest());
        for (String invalid : new String[]{
                "{}", "{\"organizationName\":\"   \"}", "{\"organizationName\":123}",
                "{\"organizationName\":\"Name\",\"purpose\":false}",
                "{\"organizationName\":\"Name\",\"status\":\"APPROVED\"}",
                "{\"organizationName\":\"Name\",\"purpose\":\"" + "a".repeat(501) + "\"}",
                "{\"organizationName\":\"" + "a".repeat(256) + "\"}"}) {
            submit(actor, UUID.randomUUID(), invalid).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mvc.perform(get(ROOT + "/me").header("Authorization", actor.bearer()).param("page", "-1"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(ROOT + "/me").header("Authorization", actor.bearer()).param("size", "101"))
                .andExpect(status().isBadRequest());
        admin().update("UPDATE identity.identities SET status='DISABLED' WHERE identity_id=?", actor.id());
        own(actor).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("IDENTITY_INACTIVE"));
        submit(actor, UUID.randomUUID(), BODY).andExpect(status().isForbidden());
    }

    @Test
    void approvedIsOpenAndReplayReadsCurrentStatus() throws Exception {
        var actor = register();
        var key = UUID.randomUUID();
        var id = requestId(submit(actor, key, BODY).andExpect(status().isCreated()).andReturn());
        assertThatThrownBy(() -> setStatus(id, "PROVISIONED")).isInstanceOf(DataAccessException.class);
        setStatus(id, "APPROVED");

        submit(actor, key, BODY).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.requestId").value(id.toString()))
                .andExpect(jsonPath("$.data.status").value("APPROVED"));
        submit(actor, UUID.randomUUID(), BODY).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(OPEN));
        assertThatThrownBy(() -> setStatus(id, "REJECTED")).isInstanceOf(DataAccessException.class);
        setStatus(id, "PROVISIONED");

        var next = requestId(submit(actor, UUID.randomUUID(), BODY).andExpect(status().isCreated()).andReturn());
        setStatus(next, "REJECTED");
        mvc.perform(get(ROOT + "/me").header("Authorization", actor.bearer()).param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].requestId").value(next.toString()))
                .andExpect(jsonPath("$.data.totalElements").value(2));
        mvc.perform(get(ROOT + "/me").header("Authorization", actor.bearer()).param("page", "1").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].requestId").value(id.toString()));
        assertThat(auditCount(id)).isEqualTo(1L);
    }

    @Test
    void concurrentDistinctAndIdenticalKeysCreateOneRequestAndOneAudit() throws Exception {
        var firstActor = register();
        var distinct = race(
                () -> submit(firstActor, UUID.randomUUID(), BODY).andReturn(),
                () -> submit(firstActor, UUID.randomUUID(), BODY).andReturn());
        assertThat(distinct.stream().map(r -> r.getResponse().getStatus())).containsExactlyInAnyOrder(201, 409);
        assertThat(auditCount(requestId(distinct.stream().filter(r -> r.getResponse().getStatus() == 201)
                .findFirst().orElseThrow()))).isEqualTo(1L);

        var secondActor = register();
        UUID key = UUID.randomUUID();
        var same = race(() -> submit(secondActor, key, BODY).andReturn(),
                () -> submit(secondActor, key, BODY).andReturn());
        assertThat(same.stream().map(r -> r.getResponse().getStatus())).containsExactlyInAnyOrder(201, 200);
        assertThat(requestId(same.get(0))).isEqualTo(requestId(same.get(1)));
        assertThat(auditCount(requestId(same.get(0)))).isEqualTo(1L);
    }

    @Test
    void invitationCanBeAcceptedWithAnOpenRequestAndReplayStillWorks() throws Exception {
        var owner = register();
        var recipient = register();
        UUID tenant = addTenantOwner(owner);
        UUID key = UUID.randomUUID();
        var id = requestId(submit(recipient, key, BODY).andExpect(status().isCreated()).andReturn());

        String invitation = invite(owner, recipient, tenant);
        Callable<MvcResult> accept = () -> acceptInvitation(recipient, invitation);
        race(accept, accept);
        assertThat(activeMemberships(recipient)).isEqualTo(1L);

        submit(recipient, UUID.randomUUID(), BODY).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ACTIVE_TENANT_MEMBERSHIP_EXISTS"));
        submit(recipient, key, BODY).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.requestId").value(id.toString()));
        own(recipient).andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].status").value("PENDING"));
    }

    @Test
    void requestSubmissionRacingInvitationAcceptanceCannotCreateAnotherMembership() throws Exception {
        var owner = register();
        var recipient = register();
        String invitation = invite(owner, recipient, addTenantOwner(owner));
        var result = race(() -> submit(recipient, UUID.randomUUID(), BODY).andReturn(),
                () -> acceptInvitation(recipient, invitation));

        var submission = result.getFirst().getResponse();
        assertThat(submission.getStatus()).isIn(201, 409);
        if (submission.getStatus() == 409) {
            String code = JsonPath.read(submission.getContentAsString(), "$.code");
            assertThat(code).isEqualTo("ACTIVE_TENANT_MEMBERSHIP_EXISTS");
        }
        assertThat(activeMemberships(recipient)).isEqualTo(1L);
    }

    @Test
    void runtimeRoleIsScopedAndAnAbortedSubmitRollsBackAudit() throws Exception {
        var actor = register();
        var other = register();
        var id = requestId(submit(actor, UUID.randomUUID(), BODY).andExpect(status().isCreated()).andReturn());
        assertThat(admin().queryForObject("""
                SELECT installed_by FROM identity.flyway_schema_history WHERE version='14' AND success
                """, String.class)).isEqualTo("ld_s01_migrator");
        assertThat(runtime.queryForObject("SELECT current_user", String.class)).isEqualTo("ld_s01_app");
        assertThat(runtime.queryForObject("SELECT count(*) FROM identity.tenant_provisioning_requests", Long.class)).isZero();
        assertThat(context.readForIdentity(other.id(), () -> runtime.queryForObject("""
                SELECT count(*) FROM identity.tenant_provisioning_requests WHERE request_id=?
                """, Long.class, id))).isZero();
        assertThatThrownBy(() -> context.writeForIdentity(other.id(), () ->
                runtime.update(INSERT, actor.id(), UUID.randomUUID(), "0".repeat(64))))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> context.writeForIdentity(actor.id(), () -> runtime.update("""
                UPDATE identity.tenant_provisioning_requests SET status='APPROVED' WHERE request_id=?
                """, id))).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> runtime.queryForObject("SELECT count(*) FROM identity.tenant_provisioning_request_audit",
                Long.class)).isInstanceOf(DataAccessException.class);

        UUID rollbackKey = UUID.randomUUID();
        var body = new TenantProvisioningRequestCreate(JsonNodeFactory.instance.stringNode("Rollback"), null);
        assertThatThrownBy(() -> new TransactionTemplate(transactions).execute(status -> {
            service.submit(other.id(), rollbackKey, body);
            throw new IllegalStateException("abort");
        })).hasMessage("abort");
        own(other).andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
        assertThat(admin().queryForObject("""
                SELECT count(*) FROM identity.tenant_provisioning_request_audit WHERE actor_identity_id=?
                """, Long.class, other.id())).isZero();
        assertThat(runtime.queryForObject("SELECT count(*) FROM identity.tenant_provisioning_requests", Long.class)).isZero();
    }

    @Test
    void exposesConcreteRuntimeOpenApiForOnlyTheRequesterRoutes() throws Exception {
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['" + ROOT + "'].post.operationId").value("api011_post"))
                .andExpect(jsonPath("$.paths['" + ROOT + "'].post.responses['201'].content['application/json'].schema").exists())
                .andExpect(jsonPath("$.paths['" + ROOT + "/me'].get.operationId").value("api012_get"))
                .andExpect(jsonPath("$.components.schemas.TenantProvisioningRequestCreate.properties.organizationName.minLength").value(1))
                .andExpect(jsonPath("$.components.schemas.TenantProvisioningRequestCreate.properties.organizationName.maxLength").value(255))
                .andExpect(jsonPath("$.components.schemas.TenantProvisioningRequestCreate.additionalProperties").value(false))
                .andExpect(jsonPath("$.paths['/api/v1/platform/tenant-provisioning-requests']").doesNotExist());
    }

    private Actor register() {
        String email = "provision-request-" + UUID.randomUUID() + "@example.test";
        UUID id = registration.registerLocal(email, "A-secure-password-123");
        return new Actor(id, email, "Bearer " + tokens.issue(id));
    }

    private record Actor(UUID id, String email, String bearer) {}

    private ResultActions submit(Actor actor, UUID key, String body) throws Exception {
        return mvc.perform(post(ROOT).header("Authorization", actor.bearer()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions own(Actor actor) throws Exception {
        return mvc.perform(get(ROOT + "/me").header("Authorization", actor.bearer()));
    }

    private UUID requestId(MvcResult result) throws Exception {
        String id = JsonPath.read(result.getResponse().getContentAsString(), "$.data.requestId");
        return UUID.fromString(id);
    }

    private String invite(Actor owner, Actor recipient, UUID tenant) throws Exception {
        mvc.perform(post("/api/v1/tenants/{tenantId}/invitations", tenant)
                        .header("Authorization", owner.bearer()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + recipient.email() + "\"}"))
                .andExpect(status().isAccepted());
        String invitations = mvc.perform(get("/api/v1/users/me/tenant-invitations")
                        .header("Authorization", recipient.bearer())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(invitations, "$.data[0].invitationId");
    }

    private MvcResult acceptInvitation(Actor recipient, String invitation) throws Exception {
        return mvc.perform(post("/api/v1/users/me/tenant-invitations/{id}/accept", invitation)
                        .header("Authorization", recipient.bearer()))
                .andExpect(status().isOk()).andReturn();
    }

    private long activeMemberships(Actor actor) {
        return admin().queryForObject("""
                SELECT count(*) FROM identity.tenant_memberships WHERE identity_id=? AND status='ACTIVE'
                """, Long.class, actor.id());
    }

    private UUID addTenantOwner(Actor owner) {
        UUID tenant = UUID.randomUUID();
        UUID membership = UUID.randomUUID();
        var admin = admin();
        admin.update("INSERT INTO identity.tenants(tenant_id,name) VALUES (?, 'Invitation test')", tenant);
        admin.update("INSERT INTO identity.tenant_memberships(membership_id,tenant_id,identity_id) VALUES (?,?,?)",
                membership, tenant, owner.id());
        admin.update("""
                INSERT INTO identity.tenant_role_assignments(tenant_id,tenant_membership_id,role_code)
                VALUES (?,?,'TENANT_OWNER')
                """, tenant, membership);
        return tenant;
    }

    private void setStatus(UUID id, String status) {
        admin().update("UPDATE identity.tenant_provisioning_requests SET status=? WHERE request_id=?", status, id);
    }

    private Long auditCount(UUID id) {
        return admin().queryForObject("""
                SELECT count(*) FROM identity.tenant_provisioning_request_audit
                WHERE request_id=? AND action='REQUEST_CREATED'
                """, Long.class, id);
    }

    private static Path writePem(String type, byte[] encoded) throws IOException {
        Path path = Files.createTempFile("liv190-test-jwt-", ".pem");
        path.toFile().deleteOnExit();
        String content = "-----BEGIN " + type + "-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(encoded)
                + "\n-----END " + type + "-----\n";
        Files.writeString(path, content, StandardCharsets.US_ASCII);
        return path;
    }

    private static JdbcTemplate admin() {
        return new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword()));
    }

    private static List<MvcResult> race(Callable<MvcResult> first, Callable<MvcResult> second) throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> { barrier.await(10, TimeUnit.SECONDS); return first.call(); });
            var b = pool.submit(() -> { barrier.await(10, TimeUnit.SECONDS); return second.call(); });
            return List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS));
        }
    }
}
