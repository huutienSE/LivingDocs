package com.livingdocs.identity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.livingdocs.identity.dto.request.ServiceTokenRequest;
import com.livingdocs.identity.model.AuthorityCommands.RevokeAuthority;
import com.livingdocs.identity.security.AuthorityWriteContext;
import com.livingdocs.identity.security.JwtTokenIssuer;
import com.livingdocs.identity.security.ServiceJwtIssuer;
import com.livingdocs.identity.service.RegistrationService;
import com.livingdocs.identity.service.TenantMembershipOperations;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest @AutoConfigureMockMvc @ActiveProfiles("db") @Testcontainers
class WorkspaceAdministrationIntegrationTest {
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
    @Autowired ServiceJwtIssuer serviceTokens;
    @Autowired AuthorityWriteContext writer;
    @Autowired TenantMembershipOperations tenantOperations;
    private final ObjectMapper json = new ObjectMapper();

    @Test void inviteAcceptWorkspaceRoleAndRevocationFlow() throws Exception {
        UUID owner = register("owner");
        UUID member = register("member");
        UUID tenant = UUID.randomUUID(), ownerMembership = UUID.randomUUID();
        JdbcTemplate admin = admin();
        admin.update("INSERT INTO identity.tenants(tenant_id,name) VALUES (?,'Administration')", tenant);
        admin.update("INSERT INTO identity.tenant_memberships(membership_id,tenant_id,identity_id) VALUES (?,?,?)",
                ownerMembership, tenant, owner);
        admin.update("INSERT INTO identity.tenant_role_assignments(tenant_id,tenant_membership_id,role_code) VALUES (?,?,'TENANT_OWNER')",
                tenant, ownerMembership);
        String tenantPath = "/api/v1/tenants/" + tenant;
        String memberEmail = admin.queryForObject("SELECT email FROM identity.identities WHERE identity_id=?",
                String.class, member);
        mvc.perform(post(tenantPath + "/invitations").header("Authorization", bearer(owner))
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"" + memberEmail + "\"}"))
                .andExpect(status().isAccepted());
        String invitations = mvc.perform(get("/api/v1/users/me/tenant-invitations")
                .header("Authorization", bearer(member))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        UUID invitation = UUID.fromString(json.readTree(invitations).path("data").get(0)
                .path("invitationId").asText());
        String accepted = mvc.perform(post("/api/v1/users/me/tenant-invitations/" + invitation + "/accept")
                .header("Authorization", bearer(member))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        UUID tenantMembership = UUID.fromString(json.readTree(accepted).path("data")
                .path("membershipId").asText());
        mvc.perform(get(tenantPath + "/memberships").header("Authorization", bearer(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[?(@.identityId=='" + member + "')].email")
                        .value(org.hamcrest.Matchers.hasItem(memberEmail)));

        String workspaces = tenantPath + "/workspaces";
        UUID key = UUID.randomUUID();
        String created = mvc.perform(post(workspaces).header("Authorization", bearer(owner))
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Engineering\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID workspace = UUID.fromString(json.readTree(created).path("data").path("workspaceId").asText());
        assertThat(json.readTree(created).path("data").path("createdAt").isTextual()).isTrue();
        mvc.perform(post(workspaces).header("Authorization", bearer(owner))
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Engineering\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspaceId").value(workspace.toString()));
        mvc.perform(post(workspaces).header("Authorization", bearer(owner))
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Different\"}")).andExpect(status().isConflict());
        mvc.perform(get(workspaces).header("Authorization", bearer(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1));

        String memberships = workspaces + "/" + workspace + "/memberships";
        String added = mvc.perform(post(memberships).header("Authorization", bearer(owner))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"tenantMembershipId\":\"" + tenantMembership + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.roleSetVersion").value(0))
                .andExpect(jsonPath("$.data.email").value(memberEmail))
                .andReturn().getResponse().getContentAsString();
        UUID workspaceMember = UUID.fromString(json.readTree(added).path("data")
                .path("workspaceMembershipId").asText());
        String rolesPath = memberships + "/" + workspaceMember + "/roles";
        mvc.perform(put(rolesPath).header("Authorization", bearer(owner))
                .header("If-Match", "\"0\"").contentType(MediaType.APPLICATION_JSON)
                .content("{\"roleCodes\":[\"TECHNICAL_LEAD\",\"DEVELOPER\"]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.roleSetVersion").value(3))
                .andExpect(jsonPath("$.data.roleCodes.length()").value(2));
        mvc.perform(put(rolesPath).header("Authorization", bearer(owner))
                .header("If-Match", "\"0\"").contentType(MediaType.APPLICATION_JSON)
                .content("{\"roleCodes\":[\"STAFF\"]}"))
                .andExpect(status().isPreconditionFailed());
        mvc.perform(get(workspaces + "/" + workspace + "/roles")
                .header("Authorization", bearer(owner))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(4));
        mvc.perform(get("/api/v1/users/me/access-context").header("Authorization", bearer(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspaceGrants[0].roles.length()").value(2));
        String memberToken = tokens.issue(member);
        ServiceTokenRequest evaluationToken = new ServiceTokenRequest();
        evaluationToken.setAudience("livingdocs-s01-internal");
        evaluationToken.setOperation("authorization:evaluate");
        evaluationToken.setMethod("POST");
        evaluationToken.setPath("/internal/v1/authorization/evaluate");
        evaluationToken.setTenantId(tenant);
        evaluationToken.setWorkspaceId(workspace);
        evaluationToken.setAction("REPOSITORY_CONNECT");
        evaluationToken.setActorTokenSha256(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(memberToken.getBytes(StandardCharsets.US_ASCII))));
        String serviceToken = serviceTokens.issue("s02", evaluationToken);
        String evaluate = """
                {"action":"REPOSITORY_CONNECT","tenantId":"%s","workspaceId":"%s"}
                """.formatted(tenant, workspace);
        mvc.perform(post("/internal/v1/authorization/evaluate").secure(true)
                .header("Authorization", "Bearer " + memberToken)
                .header("X-LD-Service-Assertion", "Bearer " + serviceToken)
                .contentType(MediaType.APPLICATION_JSON).content(evaluate))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.decision").value("ALLOW"));
        long revision = admin.queryForObject("SELECT authz_revision FROM identity.tenants WHERE tenant_id=?",
                Long.class, tenant);
        mvc.perform(delete(memberships + "/" + workspaceMember)
                .header("Authorization", bearer(owner))).andExpect(status().isNoContent());
        assertThat(admin.queryForObject("SELECT authz_revision FROM identity.tenants WHERE tenant_id=?",
                Long.class, tenant)).isGreaterThan(revision);
        mvc.perform(get("/api/v1/users/me/access-context").header("Authorization", bearer(member)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.workspaceGrants").isEmpty());
        mvc.perform(post("/internal/v1/authorization/evaluate").secure(true)
                .header("Authorization", "Bearer " + memberToken)
                .header("X-LD-Service-Assertion", "Bearer " + serviceToken)
                .contentType(MediaType.APPLICATION_JSON).content(evaluate))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.decision").value("DENY"));
        assertThat(admin.queryForObject("""
                SELECT count(*) FROM identity.workspace_role_assignments
                WHERE workspace_membership_id=? AND status='REVOKED' AND ended_at IS NOT NULL
                """, Integer.class, workspaceMember)).isEqualTo(2);

        UUID secondWorkspaceMember = addWorkspaceMember(memberships, owner, tenantMembership);
        assertThat(secondWorkspaceMember).isNotEqualTo(workspaceMember);
        mvc.perform(put(memberships + "/" + secondWorkspaceMember + "/roles")
                .header("Authorization", bearer(owner)).header("If-Match", "\"0\"")
                .contentType(MediaType.APPLICATION_JSON).content("{\"roleCodes\":[\"TECHNICAL_LEAD\"]}"))
                .andExpect(status().isOk());

        long beforeRevoke = admin.queryForObject("SELECT authz_revision FROM identity.tenants WHERE tenant_id=?",
                Long.class, tenant);
        assertThatThrownBy(() -> writer.asHuman(tenant, owner, "LIV-189 rollback test", () -> {}, () -> {
            tenantOperations.revokeMember(new RevokeAuthority(tenant, tenantMembership), owner);
            throw new IllegalStateException("abort before commit");
        })).isInstanceOf(IllegalStateException.class).hasMessage("abort before commit");
        assertThat(admin.queryForObject("SELECT authz_revision FROM identity.tenants WHERE tenant_id=?",
                Long.class, tenant)).isEqualTo(beforeRevoke);
        assertThat(admin.queryForObject("""
                SELECT status FROM identity.workspace_memberships WHERE workspace_membership_id=?
                """, String.class, secondWorkspaceMember)).isEqualTo("ACTIVE");
        assertThat(admin.queryForObject("""
                SELECT status FROM identity.tenant_memberships WHERE membership_id=?
                """, String.class, tenantMembership)).isEqualTo("ACTIVE");
        assertThat(admin.queryForObject("""
                SELECT status FROM identity.workspace_role_assignments WHERE workspace_membership_id=?
                """, String.class, secondWorkspaceMember)).isEqualTo("ACTIVE");

        mvc.perform(delete(tenantPath + "/memberships/" + tenantMembership)
                .header("Authorization", bearer(owner))).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/users/me/access-context").header("Authorization", "Bearer " + memberToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.tenantId").isEmpty());
        assertThat(admin.queryForObject("""
                SELECT count(*) FROM identity.authorization_audit
                WHERE tenant_id=? AND actor_identity_id=? AND authz_revision>? AND actor_kind='USER'
                """, Integer.class, tenant, owner, beforeRevoke)).isEqualTo(4);
        assertThat(admin.queryForObject("""
                SELECT status FROM identity.workspace_memberships WHERE workspace_membership_id=?
                """, String.class, secondWorkspaceMember)).isEqualTo("REVOKED");

        mvc.perform(post(tenantPath + "/invitations").header("Authorization", bearer(owner))
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"" + memberEmail + "\"}"))
                .andExpect(status().isAccepted());
        String listedAgain = mvc.perform(get("/api/v1/users/me/tenant-invitations")
                .header("Authorization", "Bearer " + memberToken)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String newInvitation = json.readTree(listedAgain).path("data").get(0).path("invitationId").asText();
        assertThat(newInvitation).isNotEqualTo(invitation.toString());
        String acceptedAgain = mvc.perform(post("/api/v1/users/me/tenant-invitations/" + newInvitation + "/accept")
                .header("Authorization", "Bearer " + memberToken)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        UUID newParent = UUID.fromString(json.readTree(acceptedAgain).path("data").path("membershipId").asText());
        assertThat(newParent).isNotEqualTo(tenantMembership);
        mvc.perform(post(memberships).header("Authorization", bearer(owner))
                .contentType(MediaType.APPLICATION_JSON).content("{\"tenantMembershipId\":\"" + tenantMembership + "\"}"))
                .andExpect(status().isForbidden());
        UUID newWorkspaceMember = addWorkspaceMember(memberships, owner, newParent);
        assertThat(newWorkspaceMember).isNotIn(workspaceMember, secondWorkspaceMember);
        mvc.perform(post(memberships).header("Authorization", bearer(owner))
                .contentType(MediaType.APPLICATION_JSON).content("{\"tenantMembershipId\":\"" + newParent + "\"}"))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/v1/users/me/access-context").header("Authorization", "Bearer " + memberToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.workspaceGrants").isEmpty());
        mvc.perform(post("/internal/v1/authorization/evaluate").secure(true)
                .header("Authorization", "Bearer " + memberToken)
                .header("X-LD-Service-Assertion", "Bearer " + serviceToken)
                .contentType(MediaType.APPLICATION_JSON).content(evaluate))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.decision").value("DENY"));
        mvc.perform(delete(tenantPath + "/memberships/" + ownerMembership)
                .header("Authorization", bearer(owner))).andExpect(status().isConflict());
    }

    private UUID addWorkspaceMember(String path, UUID owner, UUID tenantMembershipId) throws Exception {
        String response = mvc.perform(post(path).header("Authorization", bearer(owner))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"tenantMembershipId\":\"" + tenantMembershipId + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.tenantMembershipId").value(tenantMembershipId.toString()))
                .andExpect(jsonPath("$.data.roleCodes").isEmpty())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(json.readTree(response).path("data").path("workspaceMembershipId").asText());
    }

    @Test void concurrentAddRoleAndGrantCannotSurviveTenantRevocation() throws Exception {
        UUID owner = register("race-owner"), member = register("race-member");
        UUID tenant = UUID.randomUUID(), ownerParent = UUID.randomUUID(), memberParent = UUID.randomUUID();
        UUID firstWorkspace = UUID.randomUUID(), secondWorkspace = UUID.randomUUID();
        JdbcTemplate admin = admin();
        admin.update("INSERT INTO identity.tenants(tenant_id,name) VALUES (?,'Concurrent revoke')", tenant);
        admin.update("INSERT INTO identity.tenant_memberships(membership_id,tenant_id,identity_id) VALUES (?,?,?)",
                ownerParent, tenant, owner);
        admin.update("INSERT INTO identity.tenant_memberships(membership_id,tenant_id,identity_id) VALUES (?,?,?)",
                memberParent, tenant, member);
        admin.update("""
                INSERT INTO identity.tenant_role_assignments(tenant_id,tenant_membership_id,role_code)
                VALUES (?,?,'TENANT_OWNER')
                """, tenant, ownerParent);
        for (UUID workspace : new UUID[] {firstWorkspace, secondWorkspace}) {
            admin.update("INSERT INTO identity.workspaces(tenant_id,workspace_id,name) VALUES (?,?,'Concurrency')",
                    tenant, workspace);
        }
        String tenantPath = "/api/v1/tenants/" + tenant;
        String first = tenantPath + "/workspaces/" + firstWorkspace;
        UUID child = addWorkspaceMember(first + "/memberships", owner, memberParent);
        String ownerAuth = bearer(owner);
        var start = new CountDownLatch(1);
        java.util.List<Callable<Integer>> requests = java.util.List.of(
                () -> mvc.perform(delete(tenantPath + "/memberships/" + memberParent)
                        .header("Authorization", ownerAuth)).andReturn().getResponse().getStatus(),
                () -> mvc.perform(post(tenantPath + "/workspaces/" + secondWorkspace + "/memberships")
                        .header("Authorization", ownerAuth).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenantMembershipId\":\"" + memberParent + "\"}")).andReturn().getResponse().getStatus(),
                () -> mvc.perform(put(first + "/memberships/" + child + "/roles")
                        .header("Authorization", ownerAuth).header("If-Match", "\"0\"").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roleCodes\":[\"DEVELOPER\"]}")).andReturn().getResponse().getStatus(),
                () -> mvc.perform(post(first + "/repository-grants")
                        .header("Authorization", ownerAuth).header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"workspaceMembershipId":"%s","repositoryConnectionId":"%s",
                                 "provenance":"Concurrent membership revocation test"}
                                """.formatted(child, UUID.randomUUID()))).andReturn().getResponse().getStatus());
        try (var pool = Executors.newFixedThreadPool(requests.size())) {
            var results = requests.stream().map(request -> pool.submit(() -> {
                start.await();
                return request.call();
            })).toList();
            start.countDown();
            assertThat(results.get(0).get(10, TimeUnit.SECONDS)).isEqualTo(204);
            assertThat(results.get(1).get(10, TimeUnit.SECONDS)).isIn(201, 403);
            assertThat(results.get(2).get(10, TimeUnit.SECONDS)).isIn(200, 403);
            assertThat(results.get(3).get(10, TimeUnit.SECONDS)).isIn(201, 400, 403);
        }
        assertThat(admin.queryForObject("""
                SELECT count(*) FROM identity.workspace_memberships WHERE tenant_membership_id=? AND status='ACTIVE'
                """, Integer.class, memberParent)).isZero();
        assertThat(admin.queryForObject("""
                SELECT count(*) FROM identity.workspace_role_assignments WHERE workspace_membership_id=? AND status='ACTIVE'
                """, Integer.class, child)).isZero();
        assertThat(admin.queryForObject("""
                SELECT count(*) FROM identity.repository_grants WHERE workspace_membership_id=? AND status='ACTIVE'
                """, Integer.class, child)).isZero();
    }

    @Test void springdocAdvertisesImplementedPr3AndPr4Statuses() throws Exception {
        String body = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode paths = json.readTree(body).path("paths");
        JsonNode schemas = json.readTree(body).path("components").path("schemas");
        String tenant = "/api/v1/tenants/{tenantId}";
        String workspace = tenant + "/workspaces/{workspaceId}";
        operation(paths, tenant + "/invitations", "post", "api019_post", "202");
        operation(paths, tenant + "/invitations", "get", "liv187_owner_invitations", "200");
        operation(paths, tenant + "/repository-grants", "get", "liv187_owner_repository_grants", "200");
        assertThat(schemas.path("AccessContextResponse").path("properties").has("email")).isTrue();
        assertThat(schemas.path("AccessContextResponse").path("properties").has("tenantName")).isTrue();
        assertThat(schemas.path("RepositoryGrantResponse").path("properties").has("memberEmail")).isTrue();
        operation(paths, tenant + "/invitations/cancel", "post", "liv163_invitation_cancel", "202");
        operation(paths, "/api/v1/users/me/tenant-invitations",
                "get", "liv163_invitation_list_own", "200");
        operation(paths, "/api/v1/users/me/tenant-invitations/{invitationId}/accept",
                "post", "liv163_invitation_accept", "200");
        operation(paths, tenant + "/memberships", "get", "api023_get", "200");
        operation(paths, tenant + "/memberships/{membershipId}",
                "delete", "liv163_tenant_member_revoke", "204");
        operation(paths, tenant + "/workspaces", "get", "api028_get", "200");
        operation(paths, tenant + "/workspaces", "post", "api029_post", "201");
        operation(paths, workspace + "/memberships", "get", "api033_get", "200");
        operation(paths, workspace + "/memberships", "post", "api034_post", "201");
        operation(paths, workspace + "/memberships/{membershipId}",
                "delete", "api035_delete", "204");
        operation(paths, workspace + "/memberships/{membershipId}/roles",
                "put", "api036_put", "200");
        operation(paths, workspace + "/roles", "get", "api037_get", "200");
        operation(paths, workspace + "/repository-grants",
                "post", "liv162_grant_request", "201");
        assertThat(paths.path(tenant + "/workspaces").path("post")
                .path("responses").has("200")).isTrue();
        assertThat(paths.path(tenant + "/invitations").path("post")
                .path("requestBody").path("content").path("application/json")
                .path("schema").path("$ref").asText()).endsWith("/InviteTenantMemberRequest");
        assertThat(paths.path(workspace + "/memberships/{membershipId}/roles").path("put")
                .path("requestBody").path("content").path("application/json")
                .path("schema").path("$ref").asText()).endsWith("/ReplaceWorkspaceRolesRequest");
    }

    private void operation(JsonNode paths, String path, String method, String id, String statusCode) {
        JsonNode operation = paths.path(path).path(method);
        assertThat(operation.path("operationId").asText()).describedAs(method + " " + path).isEqualTo(id);
        assertThat(operation.path("responses").has(statusCode)).describedAs(method + " " + path).isTrue();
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
        Path path = Files.createTempFile("liv163-workspace-jwt-", ".pem");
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
