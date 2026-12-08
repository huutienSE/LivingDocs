package com.livingdocs.identity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.livingdocs.identity.dto.request.ServiceTokenRequest;
import com.livingdocs.identity.security.JwtTokenIssuer;
import com.livingdocs.identity.security.ServiceJwtIssuer;
import com.livingdocs.identity.service.RegistrationService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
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
        mvc.perform(delete(tenantPath + "/memberships/" + tenantMembership)
                .header("Authorization", bearer(owner))).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/users/me/access-context").header("Authorization", bearer(member)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.tenantId").isEmpty());
        mvc.perform(delete(tenantPath + "/memberships/" + ownerMembership)
                .header("Authorization", bearer(owner))).andExpect(status().isConflict());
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
