package com.livingdocs.identity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.livingdocs.identity.security.JwtTokenIssuer;
import com.livingdocs.identity.service.RegistrationService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest @AutoConfigureMockMvc @ActiveProfiles("db") @Testcontainers
class TenantInvitationIntegrationTest {
    @Container static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("livingdocs").withUsername("postgres").withPassword("postgres")
            .withInitScript("s01-test-schema.sql");
    private static final Path[] JWT_KEYS = jwtKeys();
    @DynamicPropertySource static void properties(DynamicPropertyRegistry p) {
        p.add("DB_URL", DB::getJdbcUrl); p.add("DB_SCHEMA", () -> "identity");
        p.add("DB_USERNAME", () -> "ld_s01_app"); p.add("DB_PASSWORD", () -> "test_app_password");
        p.add("FLYWAY_USERNAME", DB::getUsername); p.add("FLYWAY_PASSWORD", DB::getPassword);
        p.add("livingdocs.security.jwt.private-key-path", () -> JWT_KEYS[0].toString());
        p.add("livingdocs.security.jwt.public-key-path", () -> JWT_KEYS[1].toString());
    }
    @Autowired MockMvc mvc;
    @Autowired RegistrationService registration;
    @Autowired JwtTokenIssuer tokens;
    private final ObjectMapper json = new ObjectMapper();

    @Test void ownerQueueIsPaginatedAndRecipientEndpointKeepsEmailPrivate() throws Exception {
        UUID owner = register("queue-owner"), recipient = register("queue-recipient"), stranger = register("queue-stranger");
        UUID tenant = UUID.randomUUID();
        JdbcTemplate admin = admin();
        owner(admin, tenant, owner);
        String email = admin.queryForObject("SELECT email FROM identity.identities WHERE identity_id=?",
                String.class, recipient);
        invite(tenant, owner, email);
        String path = "/api/v1/tenants/" + tenant + "/invitations?page=0&size=1";
        mvc.perform(get(path).header("Authorization", bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalCount").value(1))
                .andExpect(jsonPath("$.data.items[0].recipientEmail").value(email));
        UUID secondRecipient = register("queue-second");
        String secondEmail = admin.queryForObject("SELECT email FROM identity.identities WHERE identity_id=?",
                String.class, secondRecipient);
        invite(tenant, owner, secondEmail);
        String firstPage = mvc.perform(get(path).header("Authorization", bearer(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalCount").value(2))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andReturn().getResponse().getContentAsString();
        String secondPage = mvc.perform(get(path.replace("page=0", "page=1"))
                .header("Authorization", bearer(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalCount").value(2))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(firstPage).path("data").path("items").get(0).path("invitationId").asText())
                .isNotEqualTo(json.readTree(secondPage).path("data").path("items").get(0).path("invitationId").asText());
        mvc.perform(get(path).header("Authorization", bearer(recipient))).andExpect(status().isForbidden());
        mvc.perform(get(path).header("Authorization", bearer(stranger))).andExpect(status().isForbidden());
        UUID otherTenant = UUID.randomUUID();
        owner(admin, otherTenant, stranger);
        mvc.perform(get("/api/v1/tenants/" + otherTenant + "/invitations")
                .header("Authorization", bearer(owner))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/users/me/tenant-invitations").header("Authorization", bearer(recipient)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].recipientEmail").doesNotExist());
        mvc.perform(get(path.replace("size=1", "size=101")).header("Authorization", bearer(owner)))
                .andExpect(status().isBadRequest());
        admin.update("UPDATE identity.tenant_role_assignments SET status='REVOKED', ended_at=now() WHERE tenant_id=?",
                tenant);
        mvc.perform(get(path).header("Authorization", bearer(owner))).andExpect(status().isForbidden());
    }

    @Test void ownerInviteRecipientAcceptReplayAndWrongRecipientDenied() throws Exception {
        UUID owner = register("owner"), recipient = register("recipient"), stranger = register("stranger");
        UUID tenant = UUID.randomUUID(), ownerMembership = UUID.randomUUID();
        JdbcTemplate admin = admin();
        admin.update("INSERT INTO identity.tenants(tenant_id,name) VALUES (?,'Onboarding')", tenant);
        admin.update("INSERT INTO identity.tenant_memberships(membership_id,tenant_id,identity_id) VALUES (?,?,?)",
                ownerMembership, tenant, owner);
        admin.update("INSERT INTO identity.tenant_role_assignments(tenant_id,tenant_membership_id,role_code) VALUES (?,?,'TENANT_OWNER')",
                tenant, ownerMembership);
        String invite = "/api/v1/tenants/" + tenant + "/invitations";
        String email = admin.queryForObject("SELECT email FROM identity.identities WHERE identity_id=?",
                String.class, recipient);
        mvc.perform(post(invite).header("Authorization", bearer(owner))
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"unknown@example.com\"}"))
                .andExpect(status().isAccepted());
        assertThat(admin.queryForObject("SELECT count(*) FROM identity.tenant_invitations WHERE tenant_id=?",
                Integer.class, tenant)).isZero();
        mvc.perform(post(invite).header("Authorization", bearer(stranger))
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"" + email + "\"}"))
                .andExpect(status().isForbidden());
        var inviteResult = mvc.perform(post(invite).header("Authorization", bearer(owner))
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\" " + email.toUpperCase() + " \"}"))
                .andReturn();
        assertThat(inviteResult.getResponse().getStatus())
                .describedAs("Invite SQL failure: %s",
                        inviteResult.getResolvedException() == null ? null
                                : inviteResult.getResolvedException().getCause()).isEqualTo(202);
        assertThat(json.readTree(inviteResult.getResponse().getContentAsString()).path("data").isNull()).isTrue();
        mvc.perform(post(invite).header("Authorization", bearer(owner))
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"" + email + "\"}"))
                .andExpect(status().isAccepted());
        assertThat(admin.queryForObject("SELECT count(*) FROM identity.tenant_invitations WHERE tenant_id=?",
                Integer.class, tenant)).isEqualTo(1);
        var ttlDays = admin.queryForObject("""
                SELECT EXTRACT(EPOCH FROM (expires_at - created_at))/86400
                FROM identity.tenant_invitations WHERE tenant_id=?
                """, java.math.BigDecimal.class, tenant);
        assertThat(ttlDays.doubleValue()).isBetween(6.9, 7.1);
        String own = "/api/v1/users/me/tenant-invitations";
        mvc.perform(get(own).header("Authorization", bearer(stranger)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        String visible = mvc.perform(get(own).header("Authorization", bearer(recipient)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].tenantId").value(tenant.toString()))
                .andReturn().getResponse().getContentAsString();
        JsonNode invitation = json.readTree(visible).path("data").get(0);
        UUID invitationId = UUID.fromString(invitation.path("invitationId").asText());
        String accept = own + "/" + invitationId + "/accept";
        mvc.perform(post(accept).header("Authorization", bearer(stranger)))
                .andExpect(status().isForbidden());
        String accepted = mvc.perform(post(accept).header("Authorization", bearer(recipient)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        UUID memberId = UUID.fromString(json.readTree(accepted).path("data").path("membershipId").asText());
        mvc.perform(post(accept).header("Authorization", bearer(recipient)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.membershipId").value(memberId.toString()));
        assertThat(admin.queryForObject(
                "SELECT count(*) FROM identity.tenant_memberships WHERE tenant_id=? AND identity_id=? AND status='ACTIVE'",
                Integer.class, tenant, recipient)).isEqualTo(1);
        assertThat(admin.queryForObject(
                "SELECT count(*) FROM identity.authorization_audit WHERE target_id=? AND actor_identity_id=?",
                Integer.class, memberId, recipient)).isEqualTo(1);
    }

    @Test void sameInvitationConcurrentAcceptAndExpiryAreSafe() throws Exception {
        UUID owner = register("expiry-owner"), recipient = register("expiry-recipient");
        UUID tenant = UUID.randomUUID();
        JdbcTemplate admin = admin();
        owner(admin, tenant, owner);
        String email = admin.queryForObject("SELECT email FROM identity.identities WHERE identity_id=?",
                String.class, recipient);
        invite(tenant, owner, email);
        UUID expired = admin.queryForObject(
                "SELECT invitation_id FROM identity.tenant_invitations WHERE tenant_id=?",
                UUID.class, tenant);
        admin.update("UPDATE identity.tenant_invitations SET expires_at=now()-interval '1 minute' WHERE invitation_id=?",
                expired);
        mvc.perform(post("/api/v1/users/me/tenant-invitations/" + expired + "/accept")
                .header("Authorization", bearer(recipient))).andExpect(status().isConflict());
        invite(tenant, owner, email);
        assertThat(admin.queryForObject(
                "SELECT status FROM identity.tenant_invitations WHERE invitation_id=?",
                String.class, expired)).isEqualTo("EXPIRED");
        UUID pending = admin.queryForObject("""
                SELECT invitation_id FROM identity.tenant_invitations
                WHERE tenant_id=? AND status='PENDING'
                """, UUID.class, tenant);
        CountDownLatch start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> {
                start.await();
                return mvc.perform(post("/api/v1/users/me/tenant-invitations/" + pending + "/accept")
                        .header("Authorization", bearer(recipient))).andReturn().getResponse().getStatus();
            });
            var second = workers.submit(() -> {
                start.await();
                return mvc.perform(post("/api/v1/users/me/tenant-invitations/" + pending + "/accept")
                        .header("Authorization", bearer(recipient))).andReturn().getResponse().getStatus();
            });
            start.countDown();
            assertThat(java.util.List.of(first.get(), second.get())).containsExactly(200, 200);
        }
        assertThat(admin.queryForObject(
                "SELECT count(*) FROM identity.tenant_memberships WHERE tenant_id=? AND identity_id=? AND status='ACTIVE'",
                Integer.class, tenant, recipient)).isEqualTo(1);
    }

    @Test void concurrentAcceptIsSingleMembershipAndCrossTenantConflictIsPrivate() throws Exception {
        UUID ownerA = register("owner-a"), ownerB = register("owner-b"), recipient = register("concurrent");
        UUID tenantA = UUID.randomUUID(), tenantB = UUID.randomUUID();
        JdbcTemplate admin = admin();
        owner(admin, tenantA, ownerA);
        owner(admin, tenantB, ownerB);
        String email = admin.queryForObject("SELECT email FROM identity.identities WHERE identity_id=?",
                String.class, recipient);
        invite(tenantA, ownerA, email);
        invite(tenantB, ownerB, email);
        UUID invitationA = admin.queryForObject(
                "SELECT invitation_id FROM identity.tenant_invitations WHERE tenant_id=?",
                UUID.class, tenantA);
        UUID invitationB = admin.queryForObject(
                "SELECT invitation_id FROM identity.tenant_invitations WHERE tenant_id=?",
                UUID.class, tenantB);
        CountDownLatch start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> {
                start.await();
                return mvc.perform(post("/api/v1/users/me/tenant-invitations/" + invitationA + "/accept")
                        .header("Authorization", bearer(recipient))).andReturn().getResponse().getStatus();
            });
            var second = workers.submit(() -> {
                start.await();
                return mvc.perform(post("/api/v1/users/me/tenant-invitations/" + invitationB + "/accept")
                        .header("Authorization", bearer(recipient))).andReturn().getResponse().getStatus();
            });
            start.countDown();
            assertThat(java.util.List.of(first.get(), second.get())).containsExactlyInAnyOrder(200, 409);
        }
        assertThat(admin.queryForObject(
                "SELECT count(*) FROM identity.tenant_memberships WHERE identity_id=? AND status='ACTIVE'",
                Integer.class, recipient)).isEqualTo(1);
        UUID acceptedTenant = admin.queryForObject(
                "SELECT tenant_id FROM identity.tenant_memberships WHERE identity_id=? AND status='ACTIVE'",
                UUID.class, recipient);
        UUID losingInvitation = acceptedTenant.equals(tenantA) ? invitationB : invitationA;
        mvc.perform(post("/api/v1/users/me/tenant-invitations/" + losingInvitation + "/accept")
                .header("Authorization", bearer(recipient))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(
                        "The administration action conflicts with current authority"));
        UUID losingTenant = acceptedTenant.equals(tenantA) ? tenantB : tenantA;
        UUID losingOwner = acceptedTenant.equals(tenantA) ? ownerB : ownerA;
        mvc.perform(post("/api/v1/tenants/" + losingTenant + "/invitations/cancel")
                .header("Authorization", bearer(losingOwner)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\"}")).andExpect(status().isAccepted());
        assertThat(admin.queryForObject(
                "SELECT status FROM identity.tenant_invitations WHERE invitation_id=?",
                String.class, losingInvitation)).isEqualTo("CANCELLED");
    }

    private void owner(JdbcTemplate admin, UUID tenant, UUID owner) {
        UUID membership = UUID.randomUUID();
        admin.update("INSERT INTO identity.tenants(tenant_id,name) VALUES (?,'Concurrent')", tenant);
        admin.update("INSERT INTO identity.tenant_memberships(membership_id,tenant_id,identity_id) VALUES (?,?,?)",
                membership, tenant, owner);
        admin.update("INSERT INTO identity.tenant_role_assignments(tenant_id,tenant_membership_id,role_code) VALUES (?,?,'TENANT_OWNER')",
                tenant, membership);
    }

    private void invite(UUID tenant, UUID owner, String email) throws Exception {
        mvc.perform(post("/api/v1/tenants/" + tenant + "/invitations")
                .header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\"}")).andExpect(status().isAccepted());
    }

    private UUID register(String prefix) {
        return registration.registerLocal(prefix + "-" + UUID.randomUUID() + "@example.com",
                "A-secure-password-123");
    }
    private String bearer(UUID identity) {
        return "Bearer " + tokens.issue(identity);
    }
    private static Path[] jwtKeys() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            var pair = generator.generateKeyPair();
            return new Path[]{pem("PRIVATE KEY", pair.getPrivate().getEncoded()),
                    pem("PUBLIC KEY", pair.getPublic().getEncoded())};
        } catch (Exception ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }
    private static Path pem(String type, byte[] encoded) throws Exception {
        Path path = Files.createTempFile("liv163-invitation-jwt-", ".pem");
        String content = "-----BEGIN " + type + "-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(encoded)
                + "\n-----END " + type + "-----\n";
        Files.writeString(path, content, StandardCharsets.US_ASCII);
        path.toFile().deleteOnExit();
        return path;
    }
    private JdbcTemplate admin() {
        return new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(), "postgres", "postgres"));
    }
}
