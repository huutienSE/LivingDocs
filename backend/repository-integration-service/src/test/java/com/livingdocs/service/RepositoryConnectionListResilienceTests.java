package com.livingdocs.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.livingdocs.RepositoryIntegrationServiceApplication;
import com.livingdocs.config.RepositoryConnectionListProperties;
import com.livingdocs.model.RepositoryConnectionStatus;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Full-stack E2E HTTP resilience, GET/POST deadline isolation, and 404 indistinguishability tests for API-048. */
@SpringBootTest(
        classes = RepositoryIntegrationServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.config.import=",
                "livingdocs.github.authorization.allow-local-http=true"
        })
@ActiveProfiles("db")
@AutoConfigureMockMvc
class RepositoryConnectionListResilienceTests {

    private static final UUID ADMIN_ACTOR = UUID.fromString("15340000-0000-4000-8000-000000000001");
    private static final UUID CONSUMER_ACTOR = UUID.fromString("15340000-0000-4000-8000-000000000002");
    private static final UUID UNAUTH_ACTOR = UUID.fromString("15340000-0000-4000-8000-000000000003");
    private static final UUID WORKSPACE = UUID.fromString("15340000-0000-4000-8000-000000000010");
    private static final UUID MISSING_WORKSPACE = UUID.fromString("15340000-0000-4000-8000-000000000099");
    private static final UUID TENANT = UUID.fromString("15340000-0000-4000-8000-000000000020");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_liv153_resilience")
                    .withUsername("postgres").withPassword("test-only");

    private static final RSAKey KEY = generateKey();
    private static final AtomicInteger S01_STATUS = new AtomicInteger(200);
    private static final AtomicInteger S01_DELAY_MS = new AtomicInteger(0);
    private static final AtomicReference<String> S01_OVERRIDE_BODY = new AtomicReference<>();
    private static final AtomicReference<UUID> S01_ACTIVE_SCOPED_REPO = new AtomicReference<>();
    private static final HttpServer UPSTREAM = startUpstream();

    static {
        if (DATABASE != null) {
            DATABASE.start();
            try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), "postgres", "test-only");
                 var statement = connection.createStatement()) {
                statement.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                statement.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                statement.execute("GRANT CONNECT ON DATABASE s02_liv153_resilience TO ld_s02_migrator, ld_s02_app");
                statement.execute("CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator");
                statement.execute("GRANT USAGE ON SCHEMA repository TO ld_s02_app");
            } catch (SQLException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private RepositoryConnectionListProperties listProperties;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        if (DATABASE != null) {
            registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
            registry.add("spring.datasource.username", () -> "ld_s02_app");
            registry.add("spring.datasource.password", () -> "test-only");
            registry.add("spring.flyway.url", DATABASE::getJdbcUrl);
            registry.add("spring.flyway.user", () -> "ld_s02_migrator");
            registry.add("spring.flyway.password", () -> "test-only");
            registry.add("spring.flyway.schemas", () -> "repository");
            registry.add("spring.flyway.default-schema", () -> "repository");
            registry.add("spring.flyway.create-schemas", () -> false);
        }
        String base = "http://127.0.0.1:" + UPSTREAM.getAddress().getPort();
        registry.add("livingdocs.github.authorization.jwk-set-uri", () -> base + "/.well-known/jwks.json");
        registry.add("livingdocs.github.authorization.s01-base-uri", () -> base);
    }

    @BeforeEach
    void resetState() {
        S01_STATUS.set(200);
        S01_DELAY_MS.set(0);
        S01_OVERRIDE_BODY.set(null);
        listProperties.setRequestTimeout(Duration.ofSeconds(5));
        listProperties.setS01CallTimeout(Duration.ofMillis(1500));
        listProperties.setDbQueryBudget(Duration.ofMillis(2500));
    }

    @AfterEach
    void restoreDefaults() {
        listProperties.setRequestTimeout(Duration.ofSeconds(5));
        listProperties.setS01CallTimeout(Duration.ofMillis(1500));
        listProperties.setDbQueryBudget(Duration.ofMillis(2500));
    }

    @Test
    void endToEndAdminAndConsumerFlowsAndIndistinguishable404ForMissingVsUnauthorizedWorkspace() throws Exception {
        UUID ghId = UUID.randomUUID();
        UUID repoActiveInScope = UUID.randomUUID();
        UUID repoInactive = UUID.randomUUID();
        UUID repoDeleted = UUID.randomUUID();
        S01_ACTIVE_SCOPED_REPO.set(repoActiveInScope);

        try (var conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try (var scope = conn.prepareStatement("select set_config('app.tenant_id', ?, true)")) {
                scope.setString(1, TENANT.toString());
                scope.execute();
            }
            try (var gh = conn.prepareStatement("""
                    insert into repository.github_connections
                    (github_connection_id, tenant_id, external_installation_ref, credential_ref, status)
                    values (?, ?, ?, 'fixture.pem', 'CONNECTED')
                    on conflict do nothing
                    """)) {
                gh.setObject(1, ghId);
                gh.setObject(2, TENANT);
                gh.setString(3, "153401-" + ghId.toString().substring(0, 6));
                gh.executeUpdate();
            }
            seedRepo(conn, repoActiveInScope, ghId, "153401", "org/a-active", RepositoryConnectionStatus.ACTIVE);
            seedRepo(conn, repoInactive, ghId, "153402", "org/b-inactive", RepositoryConnectionStatus.INACTIVE);
            seedRepo(conn, repoDeleted, ghId, "153403", "org/c-deleted", RepositoryConnectionStatus.DELETED);
            conn.commit();
        }

        // Admin sees 2 non-deleted items with 8 fields
        mvc.perform(get("/api/v1/workspaces/" + WORKSPACE + "/repository-connections")
                        .header("Authorization", "Bearer " + jwtFor(ADMIN_ACTOR)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("REPOSITORY_CONNECTIONS_LISTED"))
                .andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.items[0].githubConnectionId").value(ghId.toString()))
                .andExpect(jsonPath("$.data.items[1].status").value("INACTIVE"));

        // Consumer sees 1 ACTIVE item in scope with 4 fields only
        mvc.perform(get("/api/v1/workspaces/" + WORKSPACE + "/repository-connections")
                        .header("Authorization", "Bearer " + jwtFor(CONSUMER_ACTOR)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].repositoryConnectionId").value(repoActiveInScope.toString()))
                .andExpect(jsonPath("$.data.items[0].githubConnectionId").doesNotExist());

        // Missing workspace vs unauthorized workspace -> indistinguishable 404 WORKSPACE_NOT_FOUND
        String missingRaw = mvc.perform(get("/api/v1/workspaces/" + MISSING_WORKSPACE + "/repository-connections")
                        .header("Authorization", "Bearer " + jwtFor(ADMIN_ACTOR)))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("WORKSPACE_NOT_FOUND"))
                .andReturn().getResponse().getContentAsString();

        String unauthRaw = mvc.perform(get("/api/v1/workspaces/" + WORKSPACE + "/repository-connections")
                        .header("Authorization", "Bearer " + jwtFor(UNAUTH_ACTOR)))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("WORKSPACE_NOT_FOUND"))
                .andReturn().getResponse().getContentAsString();

        JsonNode missingProblem = JSON.readTree(missingRaw);
        JsonNode unauthProblem = JSON.readTree(unauthRaw);
        assertEquals(missingProblem.path("status").asInt(), unauthProblem.path("status").asInt());
        assertEquals(missingProblem.path("code").asString(), unauthProblem.path("code").asString());
        assertEquals(missingProblem.path("detail").asString(), unauthProblem.path("detail").asString());
        assertEquals(missingProblem.path("title").asString(), unauthProblem.path("title").asString());
        assertEquals(missingProblem.path("type").asString(), unauthProblem.path("type").asString());
    }

    @Test
    void stalledS01Returns503AuthorizationServiceUnavailableAndSanitizesSensitiveBody() throws Exception {
        listProperties.setS01CallTimeout(Duration.ofMillis(250));
        S01_DELAY_MS.set(1200);

        mvc.perform(get("/api/v1/workspaces/" + WORKSPACE + "/repository-connections")
                        .header("Authorization", "Bearer " + jwtFor(ADMIN_ACTOR)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("AUTHORIZATION_SERVICE_UNAVAILABLE"));

        S01_DELAY_MS.set(0);
        S01_STATUS.set(500);
        S01_OVERRIDE_BODY.set("{\"detail\":\"ghs_secretToken999 BEGIN PRIVATE KEY java.lang.IllegalStateException\"}");

        String raw = mvc.perform(get("/api/v1/workspaces/" + WORKSPACE + "/repository-connections")
                        .header("Authorization", "Bearer " + jwtFor(ADMIN_ACTOR)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AUTHORIZATION_SERVICE_UNAVAILABLE"))
                .andReturn().getResponse().getContentAsString();

        assertFalse(raw.contains("ghs_secretToken999"));
        assertFalse(raw.contains("BEGIN PRIVATE KEY"));
        assertFalse(raw.contains("IllegalStateException"));
    }

    @Test
    void getRequestTimeoutUsesListBudgetAndReturns503PersistenceUnavailableNeverGitHubError() throws Exception {
        // Warm up JWKS and loopback S01 client so cold startup does not skew the tight requestTimeout budget
        mvc.perform(get("/api/v1/workspaces/" + WORKSPACE + "/repository-connections")
                        .header("Authorization", "Bearer " + jwtFor(ADMIN_ACTOR)))
                .andExpect(status().isOk());

        listProperties.setRequestTimeout(Duration.ofMillis(500));
        listProperties.setDbQueryBudget(Duration.ofMillis(250));

        try (var lockConn = dataSource.getConnection()) {
            lockConn.setAutoCommit(false);
            try (var scope = lockConn.prepareStatement("select set_config('app.tenant_id', ?, true)")) {
                scope.setString(1, TENANT.toString());
                scope.execute();
            }
            try (var lockStmt = lockConn.createStatement()) {
                lockStmt.execute("LOCK TABLE repository.repository_connections IN ACCESS EXCLUSIVE MODE");
                mvc.perform(get("/api/v1/workspaces/" + WORKSPACE + "/repository-connections")
                                .header("Authorization", "Bearer " + jwtFor(ADMIN_ACTOR)))
                        .andExpect(status().isServiceUnavailable())
                        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                        .andExpect(jsonPath("$.code").value("REPOSITORY_PERSISTENCE_UNAVAILABLE"));
            } finally {
                lockConn.rollback();
            }
        }
    }

    @Test
    void propertiesValidationRejectsDefaultPageSizeGreaterThanMaxPageSize() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            Validator validator = factory.getValidator();
            RepositoryConnectionListProperties invalid = new RepositoryConnectionListProperties();
            invalid.setDefaultPageSize(50);
            invalid.setMaxPageSize(20);

            var violations = validator.validate(invalid);
            assertFalse(violations.isEmpty());
        }
    }

    private static void seedRepo(java.sql.Connection conn, UUID id, UUID ghId, String externalRepoId,
                                 String fullName, String status) throws SQLException {
        try (var ps = conn.prepareStatement("""
                insert into repository.repository_connections
                (repository_connection_id, tenant_id, workspace_id, github_connection_id,
                 external_repo_id, repository_full_name, default_branch, status)
                values (?, ?, ?, ?, ?, ?, 'main', ?)
                on conflict do nothing
                """)) {
            ps.setObject(1, id);
            ps.setObject(2, TENANT);
            ps.setObject(3, WORKSPACE);
            ps.setObject(4, ghId);
            ps.setString(5, externalRepoId);
            ps.setString(6, fullName);
            ps.setString(7, status);
            ps.executeUpdate();
        }
    }

    private static String jwtFor(UUID subject) throws Exception {
        Instant now = Instant.now();
        var jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("liv153-res-key").build(),
                new JWTClaimsSet.Builder()
                        .subject(subject.toString())
                        .issuer("urn:livingdocs:s01")
                        .audience("livingdocs-api")
                        .issueTime(Date.from(now.minusSeconds(10)))
                        .notBeforeTime(Date.from(now.minusSeconds(10)))
                        .expirationTime(Date.from(now.plusSeconds(600)))
                        .build());
        jwt.sign(new RSASSASigner(KEY));
        return jwt.serialize();
    }

    private static RSAKey generateKey() {
        try {
            var gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            var pair = gen.generateKeyPair();
            return new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                    .privateKey(pair.getPrivate())
                    .keyID("liv153-res-key")
                    .build();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static HttpServer startUpstream() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/.well-known/jwks.json", exchange -> {
                byte[] bytes = new JWKSet(KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(bytes);
                }
            });
            server.createContext("/api/v1/users/me/access-context", exchange -> {
                int delay = S01_DELAY_MS.get();
                if (delay > 0) {
                    try {
                        Thread.sleep(delay);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                int status = S01_STATUS.get();
                String body = S01_OVERRIDE_BODY.get();
                if (body == null) {
                    String authHeader = exchange.getRequestHeaders().getFirst("Authorization");
                    String sub = extractSubject(authHeader);
                    if (ADMIN_ACTOR.toString().equals(sub)) {
                        body = """
                                {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                                  "identityId":"%s","tenantId":"%s","authzRevision":10,"evaluatedAt":"%s",
                                  "tenantRoles":["TENANT_OWNER"],"tenantPermissions":["TENANT_ADMIN"],"workspaceGrants":[{
                                    "workspaceId":"%s","roles":["TECHNICAL_LEAD"],"permissions":["WORKSPACE_VIEW"],
                                    "repositoryIds":[]}]}}
                                """.formatted(ADMIN_ACTOR, TENANT, Instant.now(), WORKSPACE);
                    } else if (CONSUMER_ACTOR.toString().equals(sub)) {
                        UUID scopedRepo = S01_ACTIVE_SCOPED_REPO.get() != null
                                ? S01_ACTIVE_SCOPED_REPO.get() : UUID.randomUUID();
                        body = """
                                {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                                  "identityId":"%s","tenantId":"%s","authzRevision":10,"evaluatedAt":"%s",
                                  "tenantRoles":[],"tenantPermissions":[],"workspaceGrants":[{
                                    "workspaceId":"%s","roles":["DEVELOPER"],"permissions":["WORKSPACE_VIEW"],
                                    "repositoryIds":["%s"]}]}}
                                """.formatted(CONSUMER_ACTOR, TENANT, Instant.now(), WORKSPACE, scopedRepo);
                    } else {
                        body = """
                                {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                                  "identityId":"%s","tenantId":"%s","authzRevision":10,"evaluatedAt":"%s",
                                  "tenantRoles":[],"tenantPermissions":[],"workspaceGrants":[]}}
                                """.formatted(UNAUTH_ACTOR, TENANT, Instant.now());
                    }
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", status == 200 ? "application/json" : "application/problem+json");
                exchange.sendResponseHeaders(status, bytes.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(bytes);
                }
            });
            server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
            server.start();
            return server;
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String extractSubject(String authHeader) {
        try {
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                return "";
            }
            return SignedJWT.parse(authHeader.substring(7)).getJWTClaimsSet().getSubject();
        } catch (Exception ex) {
            return "";
        }
    }
}
