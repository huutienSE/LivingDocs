package com.livingdocs.identity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.livingdocs.identity.security.JwtTokenIssuer;
import com.livingdocs.identity.security.ServiceJwtIssuer;
import com.livingdocs.identity.security.JwtKeyManager;
import com.livingdocs.identity.security.TenantContext;
import com.livingdocs.identity.service.RepositoryBindingClient;
import com.livingdocs.identity.dto.request.ServiceTokenRequest;
import com.livingdocs.identity.exception.GlobalExceptionHandler;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import com.livingdocs.identity.service.RegistrationService;
import java.nio.charset.StandardCharsets;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.mockito.Mockito.when;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc @ActiveProfiles("db") @Testcontainers
class AuthorizationEvaluationIntegrationTest {
    @Container static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("livingdocs").withUsername("postgres").withPassword("postgres")
            .withInitScript("s01-test-schema.sql");
    private static final Path[] KEYS = keys();
    private static final Path REGISTRY = registry();
    @DynamicPropertySource static void properties(DynamicPropertyRegistry p) {
        p.add("DB_URL", DB::getJdbcUrl);
        p.add("DB_SCHEMA", () -> "identity");
        p.add("DB_USERNAME", () -> "ld_s01_app");
        p.add("DB_PASSWORD", () -> "test_app_password");
        p.add("FLYWAY_USERNAME", DB::getUsername);
        p.add("FLYWAY_PASSWORD", DB::getPassword);
        p.add("livingdocs.security.jwt.private-key-path", () -> KEYS[0].toString());
        p.add("livingdocs.security.jwt.public-key-path", () -> KEYS[1].toString());
        p.add("livingdocs.security.workloads.registry-path", () -> REGISTRY.toString());
        p.add("livingdocs.security.workloads.allow-insecure-transport", () -> "true");
    }
    @Autowired MockMvc mvc;
    @Autowired JwtTokenIssuer users;
    @Autowired ServiceJwtIssuer serviceTokens;
    @Autowired JwtKeyManager signingKeys;
    @Autowired TenantContext tenantContext;
    @Autowired JdbcTemplate runtimeJdbc;
    @Autowired GlobalExceptionHandler errors;
    @Autowired RegistrationService registration;
    @Autowired Environment environment;
    @MockitoBean RepositoryBindingClient binding;
    private final ObjectMapper json = new ObjectMapper();

    @Test void developerConnectAndRevocationAreFreshAndScoped() throws Exception {
        UUID actor = registration.registerLocal("pr2-" + UUID.randomUUID() + "@example.com", "A-secure-password-123");
        UUID tenant = UUID.randomUUID(), workspace = UUID.randomUUID(), other = UUID.randomUUID();
        String hash = new BCryptPasswordEncoder().encode("test-workload-secret");
        Files.writeString(REGISTRY, "[{\"id\":\"s02\",\"secretHash\":\"" + hash
                + "\",\"audiences\":[\"livingdocs-s01-internal\"],\"operations\":[\"authorization:evaluate\"],\"tenantIds\":[\"" + tenant + "\"]},"
                + "{\"id\":\"s04\",\"secretHash\":\"" + hash + "\",\"audiences\":[\"livingdocs-s01-internal\"],\"operations\":[\"authorization:evaluate\"],\"tenantIds\":[\"" + tenant + "\"]}]", StandardCharsets.UTF_8);
        UUID tm = UUID.randomUUID(), wm = UUID.randomUUID();
        JdbcTemplate admin = new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(), "postgres", "postgres"));
        admin.update("INSERT INTO identity.tenants(tenant_id,name) VALUES (?, 'A')", tenant);
        admin.update("INSERT INTO identity.tenant_memberships(membership_id,tenant_id,identity_id) VALUES (?,?,?)", tm, tenant, actor);
        admin.update("INSERT INTO identity.workspaces(workspace_id,tenant_id,name) VALUES (?,?,'A')", workspace, tenant);
        admin.update("INSERT INTO identity.workspaces(workspace_id,tenant_id,name) VALUES (?,?,'B')", other, tenant);
        admin.update("INSERT INTO identity.workspace_memberships(workspace_membership_id,tenant_id,workspace_id,tenant_membership_id,identity_id) VALUES (?,?,?,?,?)", wm, tenant, workspace, tm, actor);
        admin.update("INSERT INTO identity.workspace_role_assignments(tenant_id,workspace_id,workspace_membership_id,role_code) VALUES (?,?,?,'DEVELOPER')", tenant, workspace, wm);
        String user = users.issue(actor);
        String assertion = issue(user, tenant, workspace);
        String body = body(tenant, workspace);
        mvc.perform(post("/internal/v1/authorization/evaluate").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + user).header("X-LD-Service-Assertion", "Bearer " + assertion)
                .content(body)).andExpect(status().isOk()).andExpect(jsonPath("$.data.decision").value("ALLOW"));
        admin.update("UPDATE identity.workspace_role_assignments SET status='REVOKED', ended_at=now() WHERE workspace_membership_id=?", wm);
        evaluate(user, assertion, body, "DENY");
        admin.update("UPDATE identity.workspace_role_assignments SET status='ACTIVE', ended_at=NULL WHERE workspace_membership_id=?", wm);
        admin.update("UPDATE identity.workspace_role_assignments SET role_code='STAFF' WHERE workspace_membership_id=?", wm);
        evaluate(user, assertion, body, "DENY");
        admin.update("UPDATE identity.workspace_role_assignments SET role_code='TECHNICAL_LEAD' WHERE workspace_membership_id=?", wm);
        evaluate(user, assertion, body, "ALLOW");
        admin.update("UPDATE identity.workspace_role_assignments SET role_code='DEVELOPER' WHERE workspace_membership_id=?", wm);
        String anotherUser = users.issue(registration.registerLocal("other-" + UUID.randomUUID() + "@example.com", "A-secure-password-123"));
        mvc.perform(post("/internal/v1/authorization/evaluate").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + anotherUser).header("X-LD-Service-Assertion", "Bearer " + assertion)
                .content(body)).andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/v1/authorization/evaluate").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + assertion).header("X-LD-Service-Assertion", "Bearer " + assertion)
                .content(body)).andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/v1/authorization/evaluate").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + user).content(body)).andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/v1/auth/service-tokens").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Basic " + Base64.getEncoder().encodeToString("s02:wrong-secret".getBytes(StandardCharsets.UTF_8)))
                .content("{\"audience\":\"livingdocs-s01-internal\",\"operation\":\"authorization:evaluate\",\"method\":\"POST\",\"path\":\"/internal/v1/authorization/evaluate\",\"tenantId\":\"" + tenant + "\",\"workspaceId\":\"" + workspace + "\",\"action\":\"REPOSITORY_CONNECT\",\"actorTokenSha256\":\"" + "0".repeat(64) + "\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/v1/authorization/evaluate").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + user).header("X-LD-Service-Assertion", "Bearer " + assertion)
                .content(body(tenant, other))).andExpect(status().isUnauthorized());
        String documentWithoutRepository = body.replace("REPOSITORY_CONNECT", "DOCUMENT_AUTHOR");
        mvc.perform(post("/internal/v1/authorization/evaluate").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + user).header("X-LD-Service-Assertion", "Bearer " + assertion)
                .content(documentWithoutRepository)).andExpect(status().isUnauthorized());
        String userHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(user.getBytes(StandardCharsets.US_ASCII)));
        mvc.perform(post("/internal/v1/auth/service-tokens").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Basic " + Base64.getEncoder().encodeToString("s04:test-workload-secret".getBytes(StandardCharsets.UTF_8)))
                .content("{\"audience\":\"livingdocs-s01-internal\",\"operation\":\"authorization:evaluate\",\"method\":\"POST\",\"path\":\"/internal/v1/authorization/evaluate\",\"tenantId\":\"" + tenant + "\",\"workspaceId\":\"" + workspace + "\",\"action\":\"DOCUMENT_AUTHOR\",\"actorTokenSha256\":\"" + userHash + "\"}"))
                .andExpect(status().isForbidden());
        UUID otherTenant = UUID.randomUUID();
        String otherTenantBody = body(otherTenant, workspace);
        evaluate(user, customAssertion(user, otherTenant, workspace, "urn:livingdocs:s01", "service", Instant.now(), Instant.now().plusSeconds(30)), otherTenantBody, "DENY");
        admin.update("UPDATE identity.workspace_memberships SET status='REVOKED', ended_at=now() WHERE workspace_membership_id=?", wm);
        mvc.perform(post("/internal/v1/authorization/evaluate").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + user).header("X-LD-Service-Assertion", "Bearer " + assertion)
                .content(body)).andExpect(status().isOk()).andExpect(jsonPath("$.data.decision").value("DENY"));
        admin.update("UPDATE identity.workspace_memberships SET status='ACTIVE', ended_at=NULL WHERE workspace_membership_id=?", wm);
        admin.update("UPDATE identity.workspaces SET status='ARCHIVED' WHERE workspace_id=?", workspace);
        evaluate(user, assertion, body, "DENY");
        admin.update("UPDATE identity.workspaces SET status='ACTIVE' WHERE workspace_id=?", workspace);
        admin.update("UPDATE identity.tenant_memberships SET status='REVOKED', ended_at=now() WHERE membership_id=?", tm);
        evaluate(user, assertion, body, "DENY");
        admin.update("UPDATE identity.tenant_memberships SET status='ACTIVE', ended_at=NULL WHERE membership_id=?", tm);
        UUID repository = UUID.randomUUID();
        String repoBody = documentBody(tenant, workspace, repository, "DOCUMENT_AUTHOR");
        String repoAssertion = issue(user, tenant, workspace, repository);
        evaluate(user, repoAssertion, repoBody, "DENY");
        admin.update("INSERT INTO identity.repository_grants(tenant_id,workspace_id,workspace_membership_id,repository_connection_id,provenance,operator_identity_id) VALUES (?,?,?,?,?,?)",
                tenant, workspace, wm, repository, "Requested by a real technical lead", actor);
        evaluate(user, repoAssertion, repoBody, "DENY");
        // Test-only authoritative fixture: production has no PR2 verification mutation.
        admin.update("UPDATE identity.repository_grants SET verification_status='VERIFIED', verification_source='S02', verified_at=now(), verified_binding_revision=1 WHERE repository_connection_id=?", repository);
        when(binding.lookup(tenant, workspace, repository)).thenAnswer(ignored ->
                new RepositoryBindingClient.BindingEvidence(tenant, workspace, repository, "ACTIVE", 1, Instant.now()));
        evaluate(user, repoAssertion, repoBody, "ALLOW");
        String staffBody = documentBody(tenant, workspace, repository, "DOCUMENT_STAFF_REVIEW");
        String finalBody = documentBody(tenant, workspace, repository, "DOCUMENT_FINAL_APPROVE");
        String publishBody = documentBody(tenant, workspace, repository, "DOCUMENT_PUBLISH");
        String staffAssertion = issue(user, tenant, workspace, repository, "DOCUMENT_STAFF_REVIEW");
        String finalAssertion = issue(user, tenant, workspace, repository, "DOCUMENT_FINAL_APPROVE");
        String publishAssertion = issue(user, tenant, workspace, repository, "DOCUMENT_PUBLISH");
        evaluate(user, staffAssertion, staffBody, "DENY");
        evaluate(user, finalAssertion, finalBody, "DENY");
        evaluate(user, publishAssertion, publishBody, "DENY");
        admin.update("UPDATE identity.workspace_role_assignments SET role_code='STAFF' WHERE workspace_membership_id=?", wm);
        evaluate(user, repoAssertion, repoBody, "DENY");
        evaluate(user, staffAssertion, staffBody, "ALLOW");
        evaluate(user, finalAssertion, finalBody, "DENY");
        evaluate(user, publishAssertion, publishBody, "DENY");
        admin.update("UPDATE identity.workspace_role_assignments SET role_code='MANAGER' WHERE workspace_membership_id=?", wm);
        evaluate(user, repoAssertion, repoBody, "DENY");
        evaluate(user, staffAssertion, staffBody, "DENY");
        evaluate(user, finalAssertion, finalBody, "ALLOW");
        Long revisionBeforePublish = admin.queryForObject("SELECT authz_revision FROM identity.tenants WHERE tenant_id=?", Long.class, tenant);
        Integer auditCountBeforePublish = admin.queryForObject("SELECT count(*) FROM identity.authorization_audit WHERE tenant_id=?", Integer.class, tenant);
        evaluate(user, publishAssertion, publishBody, "ALLOW");
        assertThat(admin.queryForObject("SELECT authz_revision FROM identity.tenants WHERE tenant_id=?", Long.class, tenant)).isEqualTo(revisionBeforePublish);
        assertThat(admin.queryForObject("SELECT count(*) FROM identity.authorization_audit WHERE tenant_id=?", Integer.class, tenant)).isEqualTo(auditCountBeforePublish);
        admin.update("UPDATE identity.workspace_role_assignments SET role_code='DEVELOPER' WHERE workspace_membership_id=?", wm);
        UUID unrelatedRepository = UUID.randomUUID();
        String otherRepoBody = repoBody.replace(repository.toString(), unrelatedRepository.toString());
        evaluate(user, issue(user, tenant, workspace, unrelatedRepository), otherRepoBody, "DENY");
        admin.update("UPDATE identity.repository_grants SET status='REVOKED', ended_at=now() WHERE repository_connection_id=?", repository);
        evaluate(user, repoAssertion, repoBody, "DENY");
        assertThat(admin.queryForObject("SELECT count(*) FROM identity.repository_grants WHERE tenant_id=?", Integer.class, tenant)).isEqualTo(1);
        admin.update("UPDATE identity.tenants SET status='SUSPENDED' WHERE tenant_id=?", tenant);
        evaluate(user, assertion, body, "DENY");
        admin.update("UPDATE identity.tenants SET status='ACTIVE' WHERE tenant_id=?", tenant);
        admin.update("UPDATE identity.identities SET status='DISABLED' WHERE identity_id=?", actor);
        evaluate(user, assertion, body, "DENY");
        admin.update("UPDATE identity.identities SET status='ACTIVE',authn_version=1 WHERE identity_id=?", actor);
        evaluate(user, assertion, body, "DENY");
        String currentUser = users.issue(actor, 1);
        evaluate(currentUser, issue(currentUser, tenant, workspace, null, "REPOSITORY_CONNECT"), body, "ALLOW");

        var wrongAudience = serviceRequest(tenant, workspace, null, "REPOSITORY_CONNECT");
        wrongAudience.setAudience("livingdocs-s02-internal");
        assertBadAssertion(user, serviceTokens.issue("s02", wrongAudience), body);
        var wrongOperation = serviceRequest(tenant, workspace, null, "REPOSITORY_CONNECT");
        wrongOperation.setOperation("source:resolve");
        assertBadAssertion(user, serviceTokens.issue("s02", wrongOperation), body);
        var wrongPath = serviceRequest(tenant, workspace, null, "REPOSITORY_CONNECT");
        wrongPath.setPath("/internal/v1/source/resolve");
        assertBadAssertion(user, serviceTokens.issue("s02", wrongPath), body);
        var wrongCaller = serviceRequest(tenant, workspace, null, "REPOSITORY_CONNECT");
        assertBadAssertion(user, serviceTokens.issue("s03", wrongCaller), body);
        var wrongMethod = serviceRequest(tenant, workspace, null, "REPOSITORY_CONNECT");
        wrongMethod.setMethod("GET");
        assertBadAssertion(user, serviceTokens.issue("s02", wrongMethod), body);
        assertBadAssertion(user, customAssertion(user, tenant, workspace, "urn:wrong:issuer", "service", Instant.now(), Instant.now().plusSeconds(30)), body);
        assertBadAssertion(user, customAssertion(user, tenant, workspace, "urn:livingdocs:s01", "user", Instant.now(), Instant.now().plusSeconds(30)), body);
        assertBadAssertion(user, customAssertion(user, tenant, workspace, "urn:livingdocs:s01", "service", Instant.now().minusSeconds(120), Instant.now().minusSeconds(60)), body);
    }

    @Test void trackedBranchReadAndConfigureRequireTechnicalLeadAndFreshRepositoryAuthority() throws Exception {
        UUID actor = registration.registerLocal("liv188-" + UUID.randomUUID() + "@example.com", "A-secure-password-123");
        UUID tenant = UUID.randomUUID(), workspace = UUID.randomUUID(), otherWorkspace = UUID.randomUUID();
        UUID repository = UUID.randomUUID(), tm = UUID.randomUUID(), wm = UUID.randomUUID();
        String hash = new BCryptPasswordEncoder().encode("test-workload-secret");
        Files.writeString(REGISTRY, "[{\"id\":\"s02\",\"secretHash\":\"" + hash
                + "\",\"audiences\":[\"livingdocs-s01-internal\"],\"operations\":[\"authorization:evaluate\"],\"tenantIds\":[\"" + tenant + "\"]},"
                + "{\"id\":\"s04\",\"secretHash\":\"" + hash
                + "\",\"audiences\":[\"livingdocs-s01-internal\"],\"operations\":[\"authorization:evaluate\"],\"tenantIds\":[\"" + tenant + "\"]}]", StandardCharsets.UTF_8);
        JdbcTemplate admin = new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(), "postgres", "postgres"));
        admin.update("INSERT INTO identity.tenants(tenant_id,name) VALUES (?,'Tracked branch authority')", tenant);
        admin.update("INSERT INTO identity.tenant_memberships(membership_id,tenant_id,identity_id) VALUES (?,?,?)", tm, tenant, actor);
        admin.update("INSERT INTO identity.workspaces(workspace_id,tenant_id,name) VALUES (?,?,'Tracked branch authority')", workspace, tenant);
        admin.update("INSERT INTO identity.workspaces(workspace_id,tenant_id,name) VALUES (?,?,'Other workspace')", otherWorkspace, tenant);
        admin.update("INSERT INTO identity.workspace_memberships(workspace_membership_id,tenant_id,workspace_id,tenant_membership_id,identity_id) VALUES (?,?,?,?,?)", wm, tenant, workspace, tm, actor);
        admin.update("INSERT INTO identity.workspace_role_assignments(tenant_id,workspace_id,workspace_membership_id,role_code) VALUES (?,?,?,'TECHNICAL_LEAD')", tenant, workspace, wm);
        admin.update("INSERT INTO identity.repository_grants(tenant_id,workspace_id,workspace_membership_id,repository_connection_id,provenance,operator_identity_id) VALUES (?,?,?,?,?,?)",
                tenant, workspace, wm, repository, "Test grant for tracked branch configuration", actor);
        admin.update("UPDATE identity.repository_grants SET verification_status='VERIFIED', verification_source='S02', verified_at=now(), verified_binding_revision=1 WHERE repository_connection_id=?", repository);
        assertThat(admin.queryForObject("SELECT count(*) FROM identity.role_permissions WHERE role_code='TECHNICAL_LEAD' AND permission_code IN ('TRACKED_BRANCH_READ','TRACKED_BRANCH_CONFIGURE')", Integer.class)).isEqualTo(2);
        assertThat(admin.queryForObject("SELECT count(*) FROM identity.role_permissions WHERE role_code='DEVELOPER' AND permission_code IN ('TRACKED_BRANCH_READ','TRACKED_BRANCH_CONFIGURE')", Integer.class)).isZero();

        String user = users.issue(actor);
        String read = documentBody(tenant, workspace, repository, "TRACKED_BRANCH_READ");
        String configure = documentBody(tenant, workspace, repository, "TRACKED_BRANCH_CONFIGURE");
        String readAssertion = issue(user, tenant, workspace, repository, "TRACKED_BRANCH_READ");
        String configureAssertion = issue(user, tenant, workspace, repository, "TRACKED_BRANCH_CONFIGURE");
        when(binding.lookup(tenant, workspace, repository)).thenAnswer(ignored ->
                new RepositoryBindingClient.BindingEvidence(tenant, workspace, repository, "ACTIVE", 1, Instant.now()));
        evaluate(user, readAssertion, read, "ALLOW");
        evaluate(user, configureAssertion, configure, "ALLOW");
        var realHttp = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(
                        "http://127.0.0.1:" + environment.getRequiredProperty("local.server.port")
                                + "/internal/v1/authorization/evaluate"))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + user)
                .header("X-LD-Service-Assertion", "Bearer " + configureAssertion)
                .POST(HttpRequest.BodyPublishers.ofString(configure)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(realHttp.statusCode()).isEqualTo(200);
        assertThat(json.readTree(realHttp.body()).at("/data/decision").asText()).isEqualTo("ALLOW");
        var context = mvc.perform(get("/api/v1/users/me/access-context")
                .header("Authorization", "Bearer " + user)).andExpect(status().isOk()).andReturn();
        assertThat(json.readTree(context.getResponse().getContentAsString())
                .at("/data/workspaceGrants/0/permissions").toString())
                .contains("TRACKED_BRANCH_READ", "TRACKED_BRANCH_CONFIGURE");

        admin.update("UPDATE identity.workspace_role_assignments SET role_code='DEVELOPER' WHERE workspace_membership_id=?", wm);
        evaluate(user, readAssertion, read, "DENY");
        evaluate(user, configureAssertion, configure, "DENY");
        evaluate(user, issue(user, tenant, workspace), body(tenant, workspace), "ALLOW");
        admin.update("UPDATE identity.workspace_role_assignments SET role_code='TECHNICAL_LEAD' WHERE workspace_membership_id=?", wm);
        admin.update("UPDATE identity.repository_grants SET status='REVOKED', ended_at=now() WHERE repository_connection_id=?", repository);
        evaluate(user, readAssertion, read, "DENY");
        evaluate(user, configureAssertion, configure, "DENY");
        admin.update("UPDATE identity.repository_grants SET status='ACTIVE', ended_at=NULL WHERE repository_connection_id=?", repository);
        when(binding.lookup(tenant, workspace, repository)).thenReturn(
                new RepositoryBindingClient.BindingEvidence(tenant, workspace, repository, "INACTIVE", 1, Instant.now()));
        evaluate(user, readAssertion, read, "DENY");
        when(binding.lookup(tenant, workspace, repository)).thenThrow(new RepositoryBindingClient.Unavailable());
        mvc.perform(post("/internal/v1/authorization/evaluate").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + user)
                .header("X-LD-Service-Assertion", "Bearer " + readAssertion).content(read))
                .andExpect(status().isServiceUnavailable());

        assertBadAssertion(user, configureAssertion, read);
        String otherAssertion = issue(user, tenant, otherWorkspace, repository, "TRACKED_BRANCH_READ");
        evaluate(user, otherAssertion, documentBody(tenant, otherWorkspace, repository, "TRACKED_BRANCH_READ"), "DENY");
        var s04Request = serviceRequest(tenant, workspace, repository, "TRACKED_BRANCH_CONFIGURE");
        assertBadAssertion(user, serviceTokens.issue("s04", s04Request), configure);
        String userHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(user.getBytes(StandardCharsets.US_ASCII)));
        String tokenBody = "{\"audience\":\"livingdocs-s01-internal\",\"operation\":\"authorization:evaluate\",\"method\":\"POST\",\"path\":\"/internal/v1/authorization/evaluate\",\"tenantId\":\""
                + tenant + "\",\"workspaceId\":\"" + workspace + "\",\"repositoryConnectionId\":\""
                + repository + "\",\"action\":\"TRACKED_BRANCH_CONFIGURE\",\"actorTokenSha256\":\"" + userHash + "\"}";
        mvc.perform(post("/internal/v1/auth/service-tokens").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Basic " + Base64.getEncoder().encodeToString(
                        "s04:test-workload-secret".getBytes(StandardCharsets.UTF_8)))
                .content(tokenBody)).andExpect(status().isForbidden());
        mvc.perform(post("/internal/v1/auth/service-tokens").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Basic " + Base64.getEncoder().encodeToString(
                        "s02:test-workload-secret".getBytes(StandardCharsets.UTF_8)))
                .content(tokenBody.replace(",\"repositoryConnectionId\":\"" + repository + "\"", "")))
                .andExpect(status().isForbidden());
    }

    @Test void s03IntelligenceActionsEnforceWorkloadIsolationRoleMatrixAndFreshGrant() throws Exception {
        UUID actor = registration.registerLocal("liv202-" + UUID.randomUUID() + "@example.com", "A-secure-password-123");
        UUID tenant = UUID.randomUUID(), workspace = UUID.randomUUID(), otherWorkspace = UUID.randomUUID();
        UUID repository = UUID.randomUUID(), tm = UUID.randomUUID(), wm = UUID.randomUUID();
        String hash = new BCryptPasswordEncoder().encode("test-workload-secret");
        Files.writeString(REGISTRY, json.writeValueAsString(List.of(
                Map.of("id", "s02", "secretHash", hash, "audiences", List.of("livingdocs-s01-internal"),
                        "operations", List.of("authorization:evaluate"), "tenantIds", List.of(tenant.toString())),
                Map.of("id", "s03", "secretHash", hash, "audiences", List.of("livingdocs-s01-internal"),
                        "operations", List.of("authorization:evaluate"), "tenantIds", List.of(tenant.toString())),
                Map.of("id", "s04", "secretHash", hash, "audiences", List.of("livingdocs-s01-internal"),
                        "operations", List.of("authorization:evaluate"), "tenantIds", List.of(tenant.toString())))));
        JdbcTemplate admin = new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(), "postgres", "postgres"));
        admin.update("INSERT INTO identity.tenants(tenant_id,name) VALUES (?,'S03 intelligence authority')", tenant);
        admin.update("INSERT INTO identity.tenant_memberships(membership_id,tenant_id,identity_id) VALUES (?,?,?)", tm, tenant, actor);
        admin.update("INSERT INTO identity.workspaces(workspace_id,tenant_id,name) VALUES (?,?,'S03 workspace')", workspace, tenant);
        admin.update("INSERT INTO identity.workspaces(workspace_id,tenant_id,name) VALUES (?,?,'Other workspace')", otherWorkspace, tenant);
        admin.update("INSERT INTO identity.workspace_memberships(workspace_membership_id,tenant_id,workspace_id,tenant_membership_id,identity_id) VALUES (?,?,?,?,?)", wm, tenant, workspace, tm, actor);
        admin.update("INSERT INTO identity.workspace_role_assignments(tenant_id,workspace_id,workspace_membership_id,role_code) VALUES (?,?,?,'DEVELOPER')", tenant, workspace, wm);

        String user = users.issue(actor);
        String analysisRead = documentBody(tenant, workspace, repository, "ANALYSIS_READ");
        String analysisTrigger = documentBody(tenant, workspace, repository, "ANALYSIS_TRIGGER");
        String driftRead = documentBody(tenant, workspace, repository, "DRIFT_READ");
        String driftDismiss = documentBody(tenant, workspace, repository, "DRIFT_DISMISS");
        String suggestionDecide = documentBody(tenant, workspace, repository, "DRIFT_SUGGESTION_DECIDE");
        String policyConfigure = documentBody(tenant, workspace, repository, "DRIFT_POLICY_CONFIGURE");

        String readAssertion = issue(user, tenant, workspace, repository, "ANALYSIS_READ");
        String triggerAssertion = issue(user, tenant, workspace, repository, "ANALYSIS_TRIGGER");
        String driftReadAssertion = issue(user, tenant, workspace, repository, "DRIFT_READ");
        String dismissAssertion = issue(user, tenant, workspace, repository, "DRIFT_DISMISS");
        String suggestionAssertion = issue(user, tenant, workspace, repository, "DRIFT_SUGGESTION_DECIDE");
        String policyAssertion = issue(user, tenant, workspace, repository, "DRIFT_POLICY_CONFIGURE");

        var claims = SignedJWT.parse(driftReadAssertion).getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo("workload:s03");
        assertThat(claims.getAudience()).containsExactly("livingdocs-s01-internal");
        assertThat(claims.getStringClaim("operation")).isEqualTo("authorization:evaluate");
        assertThat(claims.getStringClaim("action")).isEqualTo("DRIFT_READ");
        assertThat(claims.getExpirationTime().toInstant()).isEqualTo(claims.getIssueTime().toInstant().plusSeconds(60));

        // API-038 hides S03 repository-scoped permissions before a grant is ACTIVE + VERIFIED.
        var beforeGrant = mvc.perform(get("/api/v1/users/me/access-context")
                .header("Authorization", "Bearer " + user)).andExpect(status().isOk()).andReturn();
        assertThat(json.readTree(beforeGrant.getResponse().getContentAsString())
                .at("/data/workspaceGrants/0/permissions").toString())
                .doesNotContain("ANALYSIS_READ", "ANALYSIS_TRIGGER", "DRIFT_READ",
                        "DRIFT_DISMISS", "DRIFT_SUGGESTION_DECIDE", "DRIFT_POLICY_CONFIGURE");

        // No grant yet -> DENY across all S03 actions.
        evaluate(user, driftReadAssertion, driftRead, "DENY");

        // Pending grant -> still DENY.
        admin.update("INSERT INTO identity.repository_grants(tenant_id,workspace_id,workspace_membership_id,repository_connection_id,provenance,operator_identity_id) VALUES (?,?,?,?,?,?)",
                tenant, workspace, wm, repository, "Test grant for S03 intelligence actions", actor);
        evaluate(user, driftReadAssertion, driftRead, "DENY");

        // Verified grant + active S02 binding -> evaluate workspace role matrix.
        admin.update("UPDATE identity.repository_grants SET verification_status='VERIFIED', verification_source='S02', verified_at=now(), verified_binding_revision=1 WHERE repository_connection_id=?", repository);
        when(binding.lookup(tenant, workspace, repository)).thenAnswer(ignored ->
                new RepositoryBindingClient.BindingEvidence(tenant, workspace, repository, "ACTIVE", 1, Instant.now()));

        // DEVELOPER: ANALYSIS_READ, ANALYSIS_TRIGGER, DRIFT_READ allowed; dismiss/suggestion/policy denied.
        evaluate(user, readAssertion, analysisRead, "ALLOW");
        evaluate(user, triggerAssertion, analysisTrigger, "ALLOW");
        evaluate(user, driftReadAssertion, driftRead, "ALLOW");
        evaluate(user, dismissAssertion, driftDismiss, "DENY");
        evaluate(user, suggestionAssertion, suggestionDecide, "DENY");
        evaluate(user, policyAssertion, policyConfigure, "DENY");

        // STAFF: ANALYSIS_READ, DRIFT_READ allowed; trigger/dismiss/suggestion/policy denied.
        admin.update("UPDATE identity.workspace_role_assignments SET role_code='STAFF' WHERE workspace_membership_id=?", wm);
        evaluate(user, readAssertion, analysisRead, "ALLOW");
        evaluate(user, triggerAssertion, analysisTrigger, "DENY");
        evaluate(user, driftReadAssertion, driftRead, "ALLOW");
        evaluate(user, dismissAssertion, driftDismiss, "DENY");
        evaluate(user, suggestionAssertion, suggestionDecide, "DENY");
        evaluate(user, policyAssertion, policyConfigure, "DENY");

        // MANAGER: ANALYSIS_READ, DRIFT_READ, DRIFT_DISMISS, DRIFT_SUGGESTION_DECIDE allowed; trigger/policy denied.
        admin.update("UPDATE identity.workspace_role_assignments SET role_code='MANAGER' WHERE workspace_membership_id=?", wm);
        evaluate(user, readAssertion, analysisRead, "ALLOW");
        evaluate(user, triggerAssertion, analysisTrigger, "DENY");
        evaluate(user, driftReadAssertion, driftRead, "ALLOW");
        evaluate(user, dismissAssertion, driftDismiss, "ALLOW");
        evaluate(user, suggestionAssertion, suggestionDecide, "ALLOW");
        evaluate(user, policyAssertion, policyConfigure, "DENY");

        // TECHNICAL_LEAD: all 6 S03 actions allowed + visible in API-038.
        admin.update("UPDATE identity.workspace_role_assignments SET role_code='TECHNICAL_LEAD' WHERE workspace_membership_id=?", wm);
        evaluate(user, readAssertion, analysisRead, "ALLOW");
        evaluate(user, triggerAssertion, analysisTrigger, "ALLOW");
        evaluate(user, driftReadAssertion, driftRead, "ALLOW");
        evaluate(user, dismissAssertion, driftDismiss, "ALLOW");
        evaluate(user, suggestionAssertion, suggestionDecide, "ALLOW");
        evaluate(user, policyAssertion, policyConfigure, "ALLOW");
        var leadContext = mvc.perform(get("/api/v1/users/me/access-context")
                .header("Authorization", "Bearer " + user)).andExpect(status().isOk()).andReturn();
        assertThat(json.readTree(leadContext.getResponse().getContentAsString())
                .at("/data/workspaceGrants/0/permissions").toString())
                .contains("ANALYSIS_READ", "ANALYSIS_TRIGGER", "DRIFT_READ",
                        "DRIFT_DISMISS", "DRIFT_SUGGESTION_DECIDE", "DRIFT_POLICY_CONFIGURE");

        // Revoked grant or inactive S02 binding -> DENY; unavailable S02 -> 503.
        admin.update("UPDATE identity.repository_grants SET status='REVOKED', ended_at=now() WHERE repository_connection_id=?", repository);
        evaluate(user, driftReadAssertion, driftRead, "DENY");
        admin.update("UPDATE identity.repository_grants SET status='ACTIVE', ended_at=NULL WHERE repository_connection_id=?", repository);
        when(binding.lookup(tenant, workspace, repository)).thenReturn(
                new RepositoryBindingClient.BindingEvidence(tenant, workspace, repository, "INACTIVE", 1, Instant.now()));
        evaluate(user, driftReadAssertion, driftRead, "DENY");
        when(binding.lookup(tenant, workspace, repository)).thenThrow(new RepositoryBindingClient.Unavailable());
        mvc.perform(post("/internal/v1/authorization/evaluate").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + user)
                .header("X-LD-Service-Assertion", "Bearer " + driftReadAssertion).content(driftRead))
                .andExpect(status().isServiceUnavailable());

        // Other workspace without membership -> DENY.
        String otherAssertion = issue(user, tenant, otherWorkspace, repository, "DRIFT_READ");
        evaluate(user, otherAssertion, documentBody(tenant, otherWorkspace, repository, "DRIFT_READ"), "DENY");

        // Cross-workload isolation: s02/s04 cannot claim S03 actions; s03 cannot claim S02/S04 actions or omit repository/actor hash.
        assertBadAssertion(user, serviceTokens.issue("s02", serviceRequest(tenant, workspace, repository, "DRIFT_READ")), driftRead);
        assertBadAssertion(user, serviceTokens.issue("s04", serviceRequest(tenant, workspace, repository, "DRIFT_DISMISS")), driftDismiss);
        assertBadAssertion(user, serviceTokens.issue("s03", serviceRequest(tenant, workspace, repository, "TRACKED_BRANCH_READ")),
                documentBody(tenant, workspace, repository, "TRACKED_BRANCH_READ"));
        assertBadAssertion(user, serviceTokens.issue("s03", serviceRequest(tenant, workspace, repository, "DOCUMENT_AUTHOR")),
                documentBody(tenant, workspace, repository, "DOCUMENT_AUTHOR"));
        String userHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(user.getBytes(StandardCharsets.US_ASCII)));
        String s03TokenBody = "{\"audience\":\"livingdocs-s01-internal\",\"operation\":\"authorization:evaluate\",\"method\":\"POST\",\"path\":\"/internal/v1/authorization/evaluate\",\"tenantId\":\""
                + tenant + "\",\"workspaceId\":\"" + workspace + "\",\"repositoryConnectionId\":\""
                + repository + "\",\"action\":\"DRIFT_READ\",\"actorTokenSha256\":\"" + userHash + "\"}";
        mvc.perform(post("/internal/v1/auth/service-tokens").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Basic " + Base64.getEncoder().encodeToString("s02:test-workload-secret".getBytes(StandardCharsets.UTF_8)))
                .content(s03TokenBody)).andExpect(status().isForbidden());
        mvc.perform(post("/internal/v1/auth/service-tokens").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Basic " + Base64.getEncoder().encodeToString("s04:test-workload-secret".getBytes(StandardCharsets.UTF_8)))
                .content(s03TokenBody)).andExpect(status().isForbidden());
        mvc.perform(post("/internal/v1/auth/service-tokens").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Basic " + Base64.getEncoder().encodeToString("s03:test-workload-secret".getBytes(StandardCharsets.UTF_8)))
                .content(s03TokenBody.replace(",\"repositoryConnectionId\":\"" + repository + "\"", "")))
                .andExpect(status().isForbidden());
        mvc.perform(post("/internal/v1/auth/service-tokens").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Basic " + Base64.getEncoder().encodeToString("s03:test-workload-secret".getBytes(StandardCharsets.UTF_8)))
                .content(s03TokenBody.replace(",\"actorTokenSha256\":\"" + userHash + "\"", "")))
                .andExpect(status().isForbidden());
        mvc.perform(post("/internal/v1/auth/service-tokens").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Basic " + Base64.getEncoder().encodeToString("s03:test-workload-secret".getBytes(StandardCharsets.UTF_8)))
                .content(s03TokenBody.replace("DRIFT_READ", "DOCUMENT_AUTHOR")))
                .andExpect(status().isForbidden());
    }

    @Test void collectionCreateRequiresFreshS04WorkspacePermissionAndNoRepository() throws Exception {
        UUID actor = registration.registerLocal("collection-" + UUID.randomUUID() + "@example.com", "A-secure-password-123");
        UUID tenant = UUID.randomUUID(), workspace = UUID.randomUUID();
        UUID tenantMembership = UUID.randomUUID(), workspaceMembership = UUID.randomUUID();
        writeSourceWorkloads(tenant, List.of("authorization:evaluate"));
        JdbcTemplate admin = new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(), "postgres", "postgres"));
        admin.update("INSERT INTO identity.tenants(tenant_id,name) VALUES (?,'Collection authority')", tenant);
        admin.update("INSERT INTO identity.tenant_memberships(membership_id,tenant_id,identity_id) VALUES (?,?,?)",
                tenantMembership, tenant, actor);
        admin.update("INSERT INTO identity.workspaces(workspace_id,tenant_id,name) VALUES (?,?,'Collection workspace')",
                workspace, tenant);
        admin.update("INSERT INTO identity.workspace_memberships(workspace_membership_id,tenant_id,workspace_id,tenant_membership_id,identity_id) VALUES (?,?,?,?,?)",
                workspaceMembership, tenant, workspace, tenantMembership, actor);

        String user = users.issue(actor);
        mvc.perform(get("/api/v1/users/me/access-context").header("Authorization", "Bearer " + user))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeWorkspaceIds[0]").value(workspace.toString()))
                .andExpect(jsonPath("$.data.workspaceGrants").isEmpty());

        String evaluation = body(tenant, workspace).replace("REPOSITORY_CONNECT", "COLLECTION_CREATE");
        String assertion = issue(user, tenant, workspace, null, "COLLECTION_CREATE");
        evaluate(user, assertion, evaluation, "DENY");

        admin.update("INSERT INTO identity.workspace_role_assignments(tenant_id,workspace_id,workspace_membership_id,role_code) VALUES (?,?,?,'TECHNICAL_LEAD')",
                tenant, workspace, workspaceMembership);
        evaluate(user, assertion, evaluation, "ALLOW");
        assertBadAssertion(user, serviceTokens.issue("s02", serviceRequest(tenant, workspace, null, "COLLECTION_CREATE")), evaluation);
        var wrongScope = serviceRequest(tenant, workspace, UUID.randomUUID(), "COLLECTION_CREATE");
        String encoded = Base64.getEncoder().encodeToString("s04:test-workload-secret".getBytes(StandardCharsets.UTF_8));
        mvc.perform(post("/internal/v1/auth/service-tokens").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Basic " + encoded).content(json.writeValueAsString(wrongScope)))
                .andExpect(status().isForbidden());

        admin.update("UPDATE identity.workspace_role_assignments SET role_code='DEVELOPER' WHERE workspace_membership_id=?",
                workspaceMembership);
        evaluate(user, assertion, evaluation, "DENY");
    }

    private String customAssertion(String user, UUID tenant, UUID workspace, String tokenIssuer,
                                   String tokenUse, Instant issued, Instant expires) throws Exception {
        String actorHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(user.getBytes(StandardCharsets.US_ASCII)));
        var claims = JwtClaimsSet.builder().issuer(tokenIssuer).subject("workload:s02")
                .audience(List.of("livingdocs-s01-internal")).issuedAt(issued).notBefore(issued)
                .expiresAt(expires).id(UUID.randomUUID().toString())
                .claim("token_use", tokenUse).claim("operation", "authorization:evaluate")
                .claim("http_method", "POST").claim("http_path", "/internal/v1/authorization/evaluate")
                .claim("tenant_id", tenant.toString()).claim("workspace_id", workspace.toString())
                .claim("action", "REPOSITORY_CONNECT").claim("actor_token_sha256", actorHash).build();
        var encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(signingKeys.signingKey())));
        var header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(signingKeys.signingKey().getKeyID()).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    @Test void sourceResolveAndValidateTokensNeedNoHumanJwt() throws Exception {
        UUID tenant = UUID.randomUUID(), workspace = UUID.randomUUID(), repository = UUID.randomUUID();
        sourceGrant(tenant, workspace, repository, true);
        String hash = new BCryptPasswordEncoder().encode("test-workload-secret");
        Files.writeString(REGISTRY, "[{\"id\":\"s03\",\"secretHash\":\"" + hash
                + "\",\"audiences\":[\"livingdocs-s02-internal\"],\"operations\":[\"source:resolve\"],\"tenantIds\":[\"" + tenant + "\"]},"
                + "{\"id\":\"s04\",\"secretHash\":\"" + hash
                + "\",\"audiences\":[\"livingdocs-s02-internal\"],\"operations\":[\"source:validate\"],\"tenantIds\":[\"" + tenant + "\"]}]", StandardCharsets.UTF_8);
        String request = "{\"audience\":\"livingdocs-s02-internal\",\"operation\":\"source:resolve\",\"method\":\"POST\",\"path\":\"/internal/v1/source/resolve\",\"tenantId\":\"" + tenant + "\",\"workspaceId\":\"" + workspace + "\",\"repositoryConnectionId\":\"" + repository + "\"}";
        var response = mvc.perform(post("/internal/v1/auth/service-tokens").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Basic " + Base64.getEncoder().encodeToString("s03:test-workload-secret".getBytes(StandardCharsets.UTF_8)))
                .content(request)).andExpect(status().isOk()).andReturn();
        String token = json.readTree(response.getResponse().getContentAsString()).at("/data/accessToken").asText();
        var claims = SignedJWT.parse(token).getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo("workload:s03");
        assertThat(claims.getAudience()).containsExactly("livingdocs-s02-internal");
        assertThat(claims.getStringClaim("operation")).isEqualTo("source:resolve");
        assertThat(claims.getClaim("actor_token_sha256")).isNull();
        var validation = mvc.perform(post("/internal/v1/auth/service-tokens").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Basic " + Base64.getEncoder().encodeToString("s04:test-workload-secret".getBytes(StandardCharsets.UTF_8)))
                .content(request.replace("source:resolve", "source:validate").replace("/source/resolve", "/source/validate")))
                .andExpect(status().isOk()).andReturn();
        String validationToken = json.readTree(validation.getResponse().getContentAsString()).at("/data/accessToken").asText();
        var validationClaims = SignedJWT.parse(validationToken).getJWTClaimsSet();
        assertThat(validationClaims.getSubject()).isEqualTo("workload:s04");
        assertThat(validationClaims.getStringClaim("operation")).isEqualTo("source:validate");
    }

    @Test void s03AndS04ReceiveScopedValidationAndContentTokensOnlyWhenRegistryAllowsThem() throws Exception {
        UUID tenant = UUID.randomUUID();
        String hash = new BCryptPasswordEncoder().encode("test-workload-secret");
        Files.writeString(REGISTRY, json.writeValueAsString(List.of(
                Map.of("id", "s02", "secretHash", hash, "audiences", List.of("livingdocs-s02-internal"),
                        "operations", List.of("source:content"), "tenantIds", List.of(tenant.toString())),
                Map.of("id", "s03", "secretHash", hash, "audiences", List.of("livingdocs-s02-internal"),
                        "operations", List.of("source:validate", "source:content"),
                        "tenantIds", List.of(tenant.toString())),
                Map.of("id", "s04", "secretHash", hash, "audiences", List.of("livingdocs-s02-internal"),
                        "operations", List.of("source:content"), "tenantIds", List.of(tenant.toString())))));
        ObjectNode request = resolveTokenRequest(tenant);
        request.put("operation", "source:validate").put("path", "/internal/v1/source/validate");
        mvc.perform(requestSourceToken("s03", request)).andExpect(status().isOk());
        request.put("operation", "source:content").put("path", "/internal/v1/source/content");
        mvc.perform(requestSourceToken("s03", request)).andExpect(status().isOk());
        var s04Response = mvc.perform(requestSourceToken("s04", request)).andExpect(status().isOk()).andReturn();
        var s04Claims = SignedJWT.parse(json.readTree(s04Response.getResponse().getContentAsString())
                .at("/data/accessToken").asText()).getJWTClaimsSet();
        assertThat(s04Claims.getSubject()).isEqualTo("workload:s04");
        assertThat(s04Claims.getStringClaim("operation")).isEqualTo("source:content");
        assertThat(s04Claims.getStringClaim("http_path")).isEqualTo("/internal/v1/source/content");
        assertThat(s04Claims.getLongClaim("binding_revision")).isEqualTo(1L);
        expectResolveDenied("s02", request);
        expectResolveDenied("s04", request.deepCopy().put("path", "/internal/v1/source/resolve"));
        expectResolveDenied("s03", request.deepCopy().put("path", "/internal/v1/source/resolve"));
        expectResolveDenied("s03", request.deepCopy().put("method", "GET"));
        expectResolveDenied("s03", request.deepCopy().put("repositoryConnectionId", UUID.randomUUID().toString())
                .put("tenantId", UUID.randomUUID().toString()));
        // s04 is denied when source:content is absent from its workload registry operations.
        writeSourceWorkloads(tenant, List.of("source:resolve", "source:validate"));
        expectResolveDenied("s04", request);
    }

    @Test void revalidationImpactRequiresScopedS04WorkloadAndCurrentGrant() throws Exception {
        UUID tenant = UUID.randomUUID();
        String hash = new BCryptPasswordEncoder().encode("test-workload-secret");
        var workloads = List.of("s02", "s03", "s04").stream().map(id -> Map.of(
                "id", id, "secretHash", hash, "tenantIds", List.of(tenant),
                "audiences", List.of("livingdocs-s03-internal", "livingdocs-s02-internal"),
                "operations", List.of("revalidation:impact"))).toList();
        Files.writeString(REGISTRY, json.writeValueAsString(workloads));
        var request = resolveTokenRequest(tenant).put("operation", "revalidation:impact")
                .put("audience", "livingdocs-s03-internal").put("path", "/internal/v1/revalidation/impact");
        var response = mvc.perform(requestSourceToken("s04", request)).andExpect(status().isOk()).andReturn();
        var claims = SignedJWT.parse(json.readTree(response.getResponse().getContentAsString())
                .at("/data/accessToken").asText()).getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo("workload:s04");
        assertThat(claims.getAudience()).containsExactly("livingdocs-s03-internal");
        assertThat(claims.getStringClaim("operation")).isEqualTo("revalidation:impact");
        assertThat(claims.getStringClaim("http_path")).isEqualTo("/internal/v1/revalidation/impact");
        assertThat(claims.getLongClaim("binding_revision")).isEqualTo(1L);
        assertThat(claims.getLongClaim("authz_revision")).isPositive();
        expectResolveDenied("s02", request);
        expectResolveDenied("s03", request);
        var missingRepository = request.deepCopy();
        missingRepository.remove("repositoryConnectionId");
        var missingWorkspace = request.deepCopy();
        missingWorkspace.remove("workspaceId");
        for (var invalid : List.of(missingRepository, missingWorkspace,
                request.deepCopy().put("method", "GET"),
                request.deepCopy().put("path", "/internal/v1/source/resolve"),
                request.deepCopy().put("audience", "livingdocs-s02-internal"),
                request.deepCopy().put("action", "DOCUMENT_AUTHOR"),
                request.deepCopy().put("actorTokenSha256", "a".repeat(64)))) {
            expectResolveDenied("s04", invalid);
        }
        UUID workspace = UUID.fromString(request.path("workspaceId").asText());
        UUID repository = UUID.fromString(request.path("repositoryConnectionId").asText());
        when(binding.lookup(tenant, workspace, repository)).thenReturn(new RepositoryBindingClient.BindingEvidence(
                tenant, workspace, repository, "DISCONNECTED", 1, Instant.now()));
        expectResolveDenied("s04", request);
        when(binding.lookup(tenant, workspace, repository)).thenReturn(new RepositoryBindingClient.BindingEvidence(
                tenant, workspace, repository, "ACTIVE", 1, Instant.now()));
        admin().update("UPDATE identity.repository_grants SET status='REVOKED', ended_at=now() WHERE tenant_id=?", tenant);
        expectResolveDenied("s04", request);
    }

    @Test void s03MappingTokenRequiresFreshActiveRepositoryBinding() throws Exception {
        UUID tenant = UUID.randomUUID();
        String hash = new BCryptPasswordEncoder().encode("test-workload-secret");
        Files.writeString(REGISTRY, json.writeValueAsString(List.of(Map.of(
                "id", "s03", "secretHash", hash, "audiences", List.of("livingdocs-s04-internal"),
                "operations", List.of("document-mapping:lookup"), "tenantIds", List.of(tenant.toString())))));
        var request = resolveTokenRequest(tenant);
        request.put("audience", "livingdocs-s04-internal");
        request.put("operation", "document-mapping:lookup");
        request.put("path", "/internal/v1/documents/source-links/lookup");
        UUID workspace = UUID.fromString(request.path("workspaceId").asText());
        UUID repository = UUID.fromString(request.path("repositoryConnectionId").asText());
        when(binding.lookup(tenant, workspace, repository)).thenReturn(null);
        mvc.perform(requestSourceToken("s03", request)).andExpect(status().isForbidden());
        when(binding.lookup(tenant, workspace, repository)).thenReturn(new RepositoryBindingClient.BindingEvidence(
                tenant, workspace, repository, "ACTIVE", 1, Instant.now()));
        mvc.perform(requestSourceToken("s03", request)).andExpect(status().isOk());
        when(binding.lookup(tenant, workspace, repository)).thenReturn(new RepositoryBindingClient.BindingEvidence(
                tenant, workspace, repository, "DISCONNECTED", 2, Instant.now()));
        mvc.perform(requestSourceToken("s03", request)).andExpect(status().isForbidden());
    }

    @Test void s04ReceivesItsOwnRepositoryScopedResolveToken() throws Exception {
        UUID tenant = UUID.randomUUID();
        writeSourceWorkloads(tenant, List.of("source:resolve", "source:validate"));
        var request = resolveTokenRequest(tenant);

        var response = mvc.perform(requestSourceToken("s04", request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SERVICE_TOKEN_ISSUED"))
                .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.data.expiresIn").value(60))
                .andReturn();
        String token = json.readTree(response.getResponse().getContentAsString()).at("/data/accessToken").asText();
        var jwt = SignedJWT.parse(token);
        assertThat(jwt.verify(new RSASSAVerifier(signingKeys.signingKey().toRSAPublicKey()))).isTrue();
        var claims = jwt.getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo("workload:s04");
        assertThat(claims.getAudience()).containsExactly("livingdocs-s02-internal");
        assertThat(claims.getStringClaim("token_use")).isEqualTo("service");
        assertThat(claims.getStringClaim("operation")).isEqualTo("source:resolve");
        assertThat(claims.getStringClaim("http_method")).isEqualTo("POST");
        assertThat(claims.getStringClaim("http_path")).isEqualTo("/internal/v1/source/resolve");
        assertThat(claims.getStringClaim("tenant_id")).isEqualTo(tenant.toString());
        assertThat(claims.getStringClaim("workspace_id")).isEqualTo(request.path("workspaceId").asText());
        assertThat(claims.getStringClaim("repository_connection_id"))
                .isEqualTo(request.path("repositoryConnectionId").asText());
        assertThat(claims.getExpirationTime().toInstant()).isEqualTo(claims.getIssueTime().toInstant().plusSeconds(60));
        assertThat(claims.getClaims()).doesNotContainKeys("action", "actor_token_sha256");
    }

    @Test void s04ResolveStillRequiresRegistryAndExactOperationScope() throws Exception {
        UUID tenant = UUID.randomUUID();
        var request = resolveTokenRequest(tenant);
        writeSourceWorkloads(tenant, List.of("source:validate"));
        expectResolveDenied("s04", request);

        writeSourceWorkloads(tenant, List.of("source:resolve", "source:validate"));
        expectResolveDenied("s02", request);
        var missingWorkspace = request.deepCopy();
        missingWorkspace.remove("workspaceId");
        var missingRepository = request.deepCopy();
        missingRepository.remove("repositoryConnectionId");
        for (var invalid : List.of(
                request.deepCopy().put("tenantId", UUID.randomUUID().toString()),
                request.deepCopy().put("audience", "livingdocs-s01-internal"),
                request.deepCopy().put("audience", "unregistered-audience"),
                request.deepCopy().put("method", "GET"),
                request.deepCopy().put("path", "/internal/v1/source/validate"),
                missingWorkspace,
                missingRepository,
                request.deepCopy().put("action", "DOCUMENT_AUTHOR"),
                request.deepCopy().put("actorTokenSha256", "a".repeat(64)))) {
            expectResolveDenied("s04", invalid);
        }
    }

    private void writeSourceWorkloads(UUID tenant, List<String> s04Operations) throws Exception {
        String hash = new BCryptPasswordEncoder().encode("test-workload-secret");
        var audiences = List.of("livingdocs-s01-internal", "livingdocs-s02-internal");
        var tenants = List.of(tenant);
        Files.writeString(REGISTRY, json.writeValueAsString(List.of(
                Map.of("id", "s02", "secretHash", hash, "audiences", audiences,
                        "operations", List.of("source:resolve"), "tenantIds", tenants),
                Map.of("id", "s04", "secretHash", hash, "audiences", audiences,
                        "operations", s04Operations, "tenantIds", tenants))));
    }

    private ObjectNode resolveTokenRequest(UUID tenant) {
        UUID workspace = UUID.randomUUID(), repository = UUID.randomUUID();
        sourceGrant(tenant, workspace, repository, true);
        return json.createObjectNode()
                .put("audience", "livingdocs-s02-internal")
                .put("operation", "source:resolve")
                .put("method", "POST")
                .put("path", "/internal/v1/source/resolve")
                .put("tenantId", tenant.toString())
                .put("workspaceId", workspace.toString())
                .put("repositoryConnectionId", repository.toString());
    }

    @Test void everyBackgroundOperationRequiresAtLeastOneCurrentVerifiedGrant() throws Exception {
        UUID tenant = UUID.randomUUID();
        String hash = new BCryptPasswordEncoder().encode("test-workload-secret");
        Files.writeString(REGISTRY, json.writeValueAsString(List.of(Map.of(
                "id", "s03", "secretHash", hash,
                "audiences", List.of("livingdocs-s02-internal", "livingdocs-s04-internal"),
                "operations", List.of("source:resolve", "source:validate", "source:content", "document-mapping:lookup"),
                "tenantIds", List.of(tenant.toString())))));
        var request = resolveTokenRequest(tenant);
        UUID workspace = UUID.fromString(request.path("workspaceId").asText());
        UUID repository = UUID.fromString(request.path("repositoryConnectionId").asText());
        JdbcTemplate admin = admin();
        for (String operation : List.of("source:resolve", "source:validate", "source:content", "document-mapping:lookup")) {
            boolean mapping = operation.equals("document-mapping:lookup");
            request.put("operation", operation).put("audience", mapping ? "livingdocs-s04-internal" : "livingdocs-s02-internal")
                    .put("path", mapping ? "/internal/v1/documents/source-links/lookup" : "/internal/v1/source/" + operation.substring(7));
            var response = mvc.perform(requestSourceToken("s03", request)).andExpect(status().isOk()).andReturn();
            var claims = SignedJWT.parse(json.readTree(response.getResponse().getContentAsString())
                    .at("/data/accessToken").asText()).getJWTClaimsSet();
            assertThat(claims.getLongClaim("binding_revision")).isEqualTo(1L);
            assertThat(claims.getLongClaim("authz_revision")).isPositive();
        }
        // An independently valid grant survives another recipient's revocation.
        sourceGrant(tenant, workspace, repository, false);
        UUID first = admin.queryForObject("SELECT grant_id FROM identity.repository_grants WHERE tenant_id=? ORDER BY grant_id LIMIT 1", UUID.class, tenant);
        admin.update("UPDATE identity.repository_grants SET status='REVOKED', ended_at=now() WHERE grant_id=?", first);
        mvc.perform(requestSourceToken("s03", request)).andExpect(status().isOk());
        admin.update("UPDATE identity.repository_grants SET status='REVOKED', ended_at=now() WHERE tenant_id=? AND status='ACTIVE'", tenant);
        expectResolveDenied("s03", request);
    }

    @Test void s05OperationsRequireExactWorkloadAndPreserveBackgroundAuthority() throws Exception {
        UUID tenant = UUID.randomUUID();
        var request = resolveTokenRequest(tenant);
        String hash = new BCryptPasswordEncoder().encode("test-workload-secret");
        Files.writeString(REGISTRY, json.writeValueAsString(List.of(
                Map.of("id", "s03", "secretHash", hash, "audiences",
                        List.of("livingdocs-s05-internal", "livingdocs-s04-internal"),
                        "operations", List.of("ai:index-sync", "ai:context:retrieve", "document-context:read"),
                        "tenantIds", List.of(tenant.toString())),
                Map.of("id", "s05", "secretHash", hash, "audiences",
                        List.of("livingdocs-s04-internal", "livingdocs-s05-internal"),
                        "operations", List.of("document-context:read", "ai:index-sync", "ai:context:retrieve"),
                        "tenantIds", List.of(tenant.toString())))));
        for (String operation : List.of("ai:index-sync", "ai:context:retrieve", "document-context:read")) {
            boolean context = operation.equals("document-context:read");
            String caller = context ? "s05" : "s03";
            String path = switch (operation) {
                case "ai:index-sync" -> "/internal/v1/ai/index-sync";
                case "ai:context:retrieve" -> "/internal/v1/ai/context/retrieval";
                default -> "/internal/v1/documents/context";
            };
            request.put("operation", operation).put("path", path)
                    .put("audience", context ? "livingdocs-s04-internal" : "livingdocs-s05-internal");
            var result = mvc.perform(requestSourceToken(caller, request)).andExpect(status().isOk()).andReturn();
            var claims = SignedJWT.parse(json.readTree(result.getResponse().getContentAsString())
                    .at("/data/accessToken").asText()).getJWTClaimsSet();
            assertThat(claims.getSubject()).isEqualTo("workload:" + caller);
            assertThat(claims.getLongClaim("binding_revision")).isEqualTo(1L);
            assertThat(claims.getLongClaim("authz_revision")).isPositive();
            expectResolveDenied(context ? "s03" : "s05", request);
            expectResolveDenied(caller, request.deepCopy().put("path", "/internal/v1/source/validate"));
        }
        admin().update("UPDATE identity.repository_grants SET status='REVOKED', ended_at=now() WHERE tenant_id=?", tenant);
        expectResolveDenied("s05", request);
    }

    @Test void executionTokenRequiresExactMethodPathWorkloadAndFreshGrant() throws Exception {
        UUID tenant = UUID.randomUUID();
        var request = resolveTokenRequest(tenant).put("audience", "livingdocs-s05-internal");
        String prefix = "/internal/v1/ai/executions";
        String execution = prefix + "/" + UUID.randomUUID();
        Map<String, String> paths = Map.of("create", prefix, "status", execution,
                "result", execution + "/result", "cancel", execution + "/cancel");
        List<String> operations = paths.keySet().stream().map(name -> "ai:execution:" + name).toList();
        String hash = new BCryptPasswordEncoder().encode("test-workload-secret");
        Files.writeString(REGISTRY, json.writeValueAsString(List.of(
                Map.of("id", "s03", "secretHash", hash, "audiences", List.of("livingdocs-s05-internal"),
                        "operations", operations, "tenantIds", List.of(tenant.toString())),
                Map.of("id", "s05", "secretHash", hash, "audiences", List.of("livingdocs-s05-internal"),
                        "operations", operations, "tenantIds", List.of(tenant.toString())))));
        for (var entry : paths.entrySet()) {
            String method = Set.of("status", "result").contains(entry.getKey()) ? "GET" : "POST";
            request.put("operation", "ai:execution:" + entry.getKey()).put("path", entry.getValue()).put("method", method);
            var result = mvc.perform(requestSourceToken("s03", request)).andExpect(status().isOk()).andReturn();
            var claims = SignedJWT.parse(json.readTree(result.getResponse().getContentAsString())
                    .at("/data/accessToken").asText()).getJWTClaimsSet();
            assertThat(claims.getStringClaim("http_method")).isEqualTo(method);
            assertThat(claims.getStringClaim("http_path")).isEqualTo(entry.getValue());
            expectResolveDenied("s05", request);
            expectResolveDenied("s03", request.deepCopy().put("method", "GET".equals(method) ? "POST" : "GET"));
            expectResolveDenied("s03", request.deepCopy().put("path", prefix + "/{executionId}"));
            expectResolveDenied("s03", request.deepCopy().put("path", entry.getValue() + "/"));
        }
        admin().update("UPDATE identity.repository_grants SET status='REVOKED', ended_at=now() WHERE tenant_id=?", tenant);
        expectResolveDenied("s03", request);
    }

    @Test void bindingRevisionMismatchUnavailableOrRevocationDuringLookupNeverIssuesToken() throws Exception {
        UUID tenant = UUID.randomUUID();
        writeSourceWorkloads(tenant, List.of("source:resolve"));
        var request = resolveTokenRequest(tenant);
        UUID workspace = UUID.fromString(request.path("workspaceId").asText());
        UUID repository = UUID.fromString(request.path("repositoryConnectionId").asText());
        when(binding.lookup(tenant, workspace, repository)).thenReturn(new RepositoryBindingClient.BindingEvidence(
                tenant, workspace, repository, "ACTIVE", 2, Instant.now()));
        expectResolveDenied("s04", request);
        when(binding.lookup(tenant, workspace, repository)).thenThrow(new RepositoryBindingClient.Unavailable());
        mvc.perform(requestSourceToken("s04", request)).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.data.accessToken").doesNotExist());
        org.mockito.Mockito.doAnswer(invocation -> {
            admin().update("UPDATE identity.repository_grants SET status='REVOKED', ended_at=now() WHERE tenant_id=?", tenant);
            return new RepositoryBindingClient.BindingEvidence(tenant, workspace, repository, "ACTIVE", 1, Instant.now());
        }).when(binding).lookup(tenant, workspace, repository);
        expectResolveDenied("s04", request);
    }

    @Test void pendingGrantsAndInactiveRecipientsCannotAuthorizeBackgroundProcessing() throws Exception {
        UUID tenant = UUID.randomUUID();
        writeSourceWorkloads(tenant, List.of("source:resolve"));
        var request = resolveTokenRequest(tenant);
        JdbcTemplate admin = admin();
        admin.update("UPDATE identity.repository_grants SET verification_status='PENDING', verified_at=NULL, verified_binding_revision=NULL WHERE tenant_id=?", tenant);
        expectResolveDenied("s04", request);
        admin.update("UPDATE identity.repository_grants SET verification_status='VERIFIED', verified_at=now(), verified_binding_revision=1 WHERE tenant_id=?", tenant);
        admin.update("UPDATE identity.workspace_memberships SET status='REVOKED', ended_at=now() WHERE tenant_id=?", tenant);
        expectResolveDenied("s04", request);
    }

    private JdbcTemplate admin() {
        return new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(), "postgres", "postgres"));
    }

    private void sourceGrant(UUID tenant, UUID workspace, UUID repository, boolean createScope) {
        UUID actor = registration.registerLocal("source-" + UUID.randomUUID() + "@example.com", "A-secure-password-123");
        UUID tm = UUID.randomUUID(), wm = UUID.randomUUID();
        JdbcTemplate admin = admin();
        if (createScope) {
            admin.update("INSERT INTO identity.tenants(tenant_id,name) VALUES (?,'C2 source')", tenant);
            admin.update("INSERT INTO identity.workspaces(workspace_id,tenant_id,name) VALUES (?,?,'C2 source')", workspace, tenant);
        }
        admin.update("INSERT INTO identity.tenant_memberships(membership_id,tenant_id,identity_id) VALUES (?,?,?)", tm, tenant, actor);
        admin.update("INSERT INTO identity.workspace_memberships(workspace_membership_id,tenant_id,workspace_id,tenant_membership_id,identity_id) VALUES (?,?,?,?,?)", wm, tenant, workspace, tm, actor);
        admin.update("INSERT INTO identity.repository_grants(tenant_id,workspace_id,workspace_membership_id,repository_connection_id,provenance,operator_identity_id) VALUES (?,?,?,?,?,?)",
                tenant, workspace, wm, repository, "C2 scoped background processing fixture", actor);
        admin.update("UPDATE identity.repository_grants SET verification_status='VERIFIED', verification_source='S02', verified_at=now(), verified_binding_revision=1 WHERE tenant_id=? AND workspace_membership_id=?", tenant, wm);
        when(binding.lookup(tenant, workspace, repository)).thenAnswer(invocation -> new RepositoryBindingClient.BindingEvidence(
                tenant, workspace, repository, "ACTIVE", 1, Instant.now()));
    }

    private MockHttpServletRequestBuilder requestSourceToken(String workload, ObjectNode request) {
        String basic = Base64.getEncoder().encodeToString((workload + ":test-workload-secret").getBytes(StandardCharsets.UTF_8));
        return post("/internal/v1/auth/service-tokens").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Basic " + basic).content(request.toString());
    }

    private void expectResolveDenied(String workload, ObjectNode request) throws Exception {
        mvc.perform(requestSourceToken(workload, request))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKLOAD_SCOPE_DENIED"))
                .andExpect(jsonPath("$.data.accessToken").doesNotExist());
    }

    @Test void runtimeOpenApiListsInternalContracts() throws Exception {
        var response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        var api = json.readTree(response.getResponse().getContentAsString());
        assertThat(api.at("/paths/~1api~1v1~1auth~1register/post/operationId").asText()).isEqualTo("api001_post");
        assertThat(api.at("/paths/~1api~1v1~1auth~1login/post/operationId").asText()).isEqualTo("api002_post");
        assertThat(api.at("/paths/~1api~1v1~1users~1me~1access-context/get/operationId").asText()).isEqualTo("api038_get");
        assertThat(api.at("/paths/~1internal~1v1~1auth~1service-tokens/post/operationId").asText())
                .isEqualTo("issueServiceToken");
        assertThat(api.at("/paths/~1internal~1v1~1authorization~1evaluate/post/operationId").asText())
                .isEqualTo("api039_post");
        assertThat(api.at("/paths/~1internal~1v1~1auth~1service-tokens/post/requestBody/content/application~1json/schema").isMissingNode()).isFalse();
        assertThat(api.at("/paths/~1internal~1v1~1authorization~1evaluate/post/requestBody/content/application~1json/schema").isMissingNode()).isFalse();
        assertThat(api.at("/paths/~1internal~1v1~1authorization~1evaluate/post/responses/200").isMissingNode()).isFalse();
        var connectExample = api.at("/paths/~1internal~1v1~1authorization~1evaluate/post/requestBody/content/application~1json/examples/repositoryConnect/value");
        assertThat(connectExample.isMissingNode()).isFalse();
        assertThat(connectExample.toString()).contains("REPOSITORY_CONNECT").doesNotContain("repositoryConnectionId");
        var trackedRead = api.at("/paths/~1internal~1v1~1authorization~1evaluate/post/requestBody/content/application~1json/examples/trackedBranchRead/value");
        var trackedConfigure = api.at("/paths/~1internal~1v1~1authorization~1evaluate/post/requestBody/content/application~1json/examples/trackedBranchConfigure/value");
        var driftRead = api.at("/paths/~1internal~1v1~1authorization~1evaluate/post/requestBody/content/application~1json/examples/driftRead/value");
        var driftDismiss = api.at("/paths/~1internal~1v1~1authorization~1evaluate/post/requestBody/content/application~1json/examples/driftDismiss/value");
        assertThat(trackedRead.toString()).contains("TRACKED_BRANCH_READ", "repositoryConnectionId");
        assertThat(trackedConfigure.toString()).contains("TRACKED_BRANCH_CONFIGURE", "repositoryConnectionId");
        assertThat(driftRead.toString()).contains("DRIFT_READ", "repositoryConnectionId");
        assertThat(driftDismiss.toString()).contains("DRIFT_DISMISS", "repositoryConnectionId");
        assertThat(api.at("/components/schemas/AuthorizationEvaluationRequest/properties/action/enum").toString())
                .contains("TRACKED_BRANCH_READ", "TRACKED_BRANCH_CONFIGURE", "ANALYSIS_READ", "ANALYSIS_TRIGGER",
                        "DRIFT_READ", "DRIFT_DISMISS", "DRIFT_SUGGESTION_DECIDE", "DRIFT_POLICY_CONFIGURE");
        var documentExample = api.at("/paths/~1internal~1v1~1authorization~1evaluate/post/requestBody/content/application~1json/examples/documentPublish/value");
        assertThat(documentExample.toString()).contains("DOCUMENT_PUBLISH", "repositoryConnectionId");
        var sourceExample = api.at("/paths/~1internal~1v1~1auth~1service-tokens/post/requestBody/content/application~1json/examples/s03SourceResolve/value");
        var s03AuthExample = api.at("/paths/~1internal~1v1~1auth~1service-tokens/post/requestBody/content/application~1json/examples/s03Authorization/value");
        assertThat(sourceExample.toString()).contains("source:resolve", "repositoryConnectionId");
        assertThat(s03AuthExample.toString()).contains("authorization:evaluate", "DRIFT_READ", "repositoryConnectionId");
        String s04ResolveExample = "/paths/~1internal~1v1~1auth~1service-tokens/post/requestBody/content/application~1json/examples/s04SourceResolve";
        var runtimeResolve = api.at(s04ResolveExample);
        assertThat(runtimeResolve.path("value")).isEqualTo(sourceExample);
        var options = new LoaderOptions();
        options.setMaxAliasesForCollections(200);
        try (var reader = Files.newBufferedReader(Path.of("../../contracts/openapi/s01-identity.yaml"))) {
            var spec = json.valueToTree(new Yaml(options).load(reader));
            assertThat(runtimeResolve).isEqualTo(spec.at(s04ResolveExample));
            assertThat(s03AuthExample).isEqualTo(spec.at("/paths/~1internal~1v1~1auth~1service-tokens/post/requestBody/content/application~1json/examples/s03Authorization/value"));
            assertThat(trackedRead).isEqualTo(spec.at("/paths/~1internal~1v1~1authorization~1evaluate/post/requestBody/content/application~1json/examples/trackedBranchRead/value"));
            assertThat(trackedConfigure).isEqualTo(spec.at("/paths/~1internal~1v1~1authorization~1evaluate/post/requestBody/content/application~1json/examples/trackedBranchConfigure/value"));
            assertThat(driftRead).isEqualTo(spec.at("/paths/~1internal~1v1~1authorization~1evaluate/post/requestBody/content/application~1json/examples/driftRead/value"));
            assertThat(driftDismiss).isEqualTo(spec.at("/paths/~1internal~1v1~1authorization~1evaluate/post/requestBody/content/application~1json/examples/driftDismiss/value"));
            assertThat(api.at("/components/schemas/AuthorizationEvaluationRequest/properties/action/enum"))
                    .isEqualTo(spec.at("/components/schemas/AuthorizationEvaluationRequest/properties/action/enum"));
        }
        var evaluateResponses = api.at("/paths/~1internal~1v1~1authorization~1evaluate/post/responses");
        assertThat(evaluateResponses.at("/200/content/application~1json/schema").isMissingNode()).isFalse();
        assertThat(evaluateResponses.at("/200/content/application~1json/examples/allow/value").toString())
                .contains("\"decision\":\"ALLOW\"");
        assertThat(evaluateResponses.at("/200/content/application~1json/examples/deny/value").toString())
                .contains("\"decision\":\"DENY\"");
        for (int status : new int[] {400, 401, 403, 503}) {
            assertThat(evaluateResponses.at("/" + status + "/content/application~1problem+json/example/status").asInt())
                    .isEqualTo(status);
        }
        var tokenResponses = api.at("/paths/~1internal~1v1~1auth~1service-tokens/post/responses");
        assertThat(tokenResponses.at("/200/content/application~1json/schema").isMissingNode()).isFalse();
        assertThat(tokenResponses.at("/200/content/application~1json/example").toString())
                .contains("<signed-service-jwt>");
        for (String schema : new String[] {"LoginResponse", "ServiceTokenResponse"}) {
            assertThat(api.at("/components/schemas/" + schema + "/required").toString())
                    .contains("accessToken", "tokenType", "expiresIn");
        }
        assertThat(api.at("/components/schemas/AccessContextResponse/required").toString())
                .contains("tenantId");
        assertThat(api.at("/components/schemas/AuthorizationEvaluationResponse/required").toString())
                .contains("decision", "action", "tenantId", "workspaceId", "authzRevision", "evaluatedAt", "decisionId");
        var security = api.at("/paths/~1internal~1v1~1authorization~1evaluate/post/security");
        assertThat(security.size()).isEqualTo(1);
        assertThat(security.get(0).has("bearerAuth")).isTrue();
        assertThat(security.get(0).has("serviceAssertion")).isTrue();
    }

    @Test void unavailableAuthorityIs503AndPublicRegistrationContractStays500() {
        var dbFailure = new DataAccessResourceFailureException("test-only database outage");
        var internal = new MockHttpServletRequest("POST", "/internal/v1/authorization/evaluate");
        var registration = new MockHttpServletRequest("POST", "/api/v1/auth/register");
        assertThat(errors.authorityUnavailable(dbFailure, internal).getStatusCode().value()).isEqualTo(503);
        assertThat(errors.authorityUnavailable(dbFailure, registration).getStatusCode().value()).isEqualTo(500);
    }

    @Test void authorityReadUsesOneRepeatableSnapshotUnderConcurrentRevisionChange() throws Exception {
        UUID tenant = UUID.randomUUID();
        JdbcTemplate admin = new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(), "postgres", "postgres"));
        admin.update("INSERT INTO identity.tenants(tenant_id,name) VALUES (?, 'Snapshot')", tenant);
        Long startingRevision = admin.queryForObject("SELECT authz_revision FROM identity.tenants WHERE tenant_id=?", Long.class, tenant);
        CountDownLatch firstRead = new CountDownLatch(1);
        CountDownLatch continueRead = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var observed = executor.submit(() -> tenantContext.readInTenant(tenant, () -> {
                Long before = runtimeJdbc.queryForObject("SELECT authz_revision FROM identity.tenants WHERE tenant_id=?", Long.class, tenant);
                firstRead.countDown();
                try {
                    if (!continueRead.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Snapshot test timed out");
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
                Long after = runtimeJdbc.queryForObject("SELECT authz_revision FROM identity.tenants WHERE tenant_id=?", Long.class, tenant);
                return List.of(before, after);
            }));
            assertThat(firstRead.await(5, TimeUnit.SECONDS)).isTrue();
            admin.update("UPDATE identity.tenants SET authz_revision=authz_revision+1 WHERE tenant_id=?", tenant);
            continueRead.countDown();
            assertThat(observed.get(5, TimeUnit.SECONDS)).containsExactly(startingRevision, startingRevision);
            assertThat(tenantContext.readInTenant(tenant, () -> runtimeJdbc.queryForObject(
                    "SELECT authz_revision FROM identity.tenants WHERE tenant_id=?", Long.class, tenant))).isEqualTo(startingRevision + 1);
        } finally {
            continueRead.countDown();
        }
    }

    private ServiceTokenRequest serviceRequest(UUID tenant, UUID workspace, UUID repository, String action) {
        var request = new ServiceTokenRequest();
        request.setAudience("livingdocs-s01-internal");
        request.setOperation("authorization:evaluate");
        request.setMethod("POST");
        request.setPath("/internal/v1/authorization/evaluate");
        request.setTenantId(tenant);
        request.setWorkspaceId(workspace);
        request.setRepositoryConnectionId(repository);
        request.setAction(action);
        request.setActorTokenSha256("0".repeat(64));
        return request;
    }
    private void assertBadAssertion(String user, String assertion, String body) throws Exception {
        mvc.perform(post("/internal/v1/authorization/evaluate").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + user).header("X-LD-Service-Assertion", "Bearer " + assertion)
                .content(body)).andExpect(status().isUnauthorized());
    }

    private String issue(String user, UUID tenant, UUID workspace) throws Exception {
        return issue(user, tenant, workspace, null);
    }
    private String issue(String user, UUID tenant, UUID workspace, UUID repository) throws Exception {
        return issue(user, tenant, workspace, repository,
                repository == null ? "REPOSITORY_CONNECT" : "DOCUMENT_AUTHOR");
    }
    private String issue(String user, UUID tenant, UUID workspace, UUID repository, String action) throws Exception {
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(user.getBytes(StandardCharsets.US_ASCII)));
        String body = "{\"audience\":\"livingdocs-s01-internal\",\"operation\":\"authorization:evaluate\",\"method\":\"POST\",\"path\":\"/internal/v1/authorization/evaluate\",\"tenantId\":\"" + tenant + "\",\"workspaceId\":\"" + workspace + "\",\"action\":\"" + action + "\",\"actorTokenSha256\":\"" + hash + "\""
                + (repository == null ? "" : ",\"repositoryConnectionId\":\"" + repository + "\"") + "}";
        String workload = "REPOSITORY_CONNECT".equals(action) || action.startsWith("TRACKED_BRANCH_")
                ? "s02"
                : (action.startsWith("ANALYSIS_") || action.startsWith("DRIFT_") ? "s03" : "s04");
        var response = mvc.perform(post("/internal/v1/auth/service-tokens").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Basic " + Base64.getEncoder().encodeToString((workload + ":test-workload-secret").getBytes(StandardCharsets.UTF_8)))
                .content(body)).andExpect(status().isOk()).andReturn();
        return json.readTree(response.getResponse().getContentAsString()).at("/data/accessToken").asText();
    }
    private String body(UUID tenant, UUID workspace) {
        return "{\"action\":\"REPOSITORY_CONNECT\",\"tenantId\":\"" + tenant + "\",\"workspaceId\":\"" + workspace + "\"}";
    }
    private String documentBody(UUID tenant, UUID workspace, UUID repository, String action) {
        return "{\"action\":\"" + action + "\",\"tenantId\":\"" + tenant
                + "\",\"workspaceId\":\"" + workspace + "\",\"repositoryConnectionId\":\""
                + repository + "\"}";
    }
    private void evaluate(String user, String assertion, String body, String expected) throws Exception {
        mvc.perform(post("/internal/v1/authorization/evaluate").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + user).header("X-LD-Service-Assertion", "Bearer " + assertion)
                .content(body)).andExpect(status().isOk()).andExpect(jsonPath("$.data.decision").value(expected));
    }
    private static Path registry() {
        try {
            Path path = Files.createTempFile("liv138-workloads-", ".json");
            String hash = new BCryptPasswordEncoder().encode("test-workload-secret");
            Files.writeString(path, "[{\"id\":\"s02\",\"secretHash\":\"" + hash + "\",\"audiences\":[\"livingdocs-s01-internal\"],\"operations\":[\"authorization:evaluate\"],\"tenantIds\":[]}]", StandardCharsets.UTF_8);
            return path;
        } catch (Exception ex) { throw new ExceptionInInitializerError(ex); }
    }
    private static Path[] keys() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA"); generator.initialize(2048);
            var pair = generator.generateKeyPair();
            Path[] paths = {Files.createTempFile("liv138-pr2-private", ".pem"), Files.createTempFile("liv138-pr2-public", ".pem")};
            Files.writeString(paths[0], pem("PRIVATE KEY", pair.getPrivate().getEncoded()));
            Files.writeString(paths[1], pem("PUBLIC KEY", pair.getPublic().getEncoded()));
            return paths;
        } catch (Exception ex) { throw new ExceptionInInitializerError(ex); }
    }
    private static String pem(String type, byte[] bytes) {
        return "-----BEGIN " + type + "-----\n" + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(bytes)
                + "\n-----END " + type + "-----\n";
    }
}
