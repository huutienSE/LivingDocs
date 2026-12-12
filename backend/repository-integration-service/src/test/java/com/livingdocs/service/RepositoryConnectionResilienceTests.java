package com.livingdocs.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.livingdocs.RepositoryIntegrationServiceApplication;
import com.livingdocs.config.GitHubAuthorizationProperties;
import com.livingdocs.config.RepositoryConnectionProperties;
import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.support.GitHubAppHttpFixture;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.interfaces.RSAPublicKey;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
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
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** End-to-end HTTP resilience, bounded deadline, transient-only retry, and error sanitization tests (D06, D09). */
@SpringBootTest(
        classes = RepositoryIntegrationServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.config.import=",
                "livingdocs.github.authorization.allow-local-http=true",
                "livingdocs.github.authorization.app-id=151",
                "livingdocs.github.authorization.app-slug=livingdocs-test",
                "livingdocs.github.authorization.app-name=LivingDocs Test",
                "livingdocs.github.authorization.client-id=Iv1.fixture151",
                "livingdocs.github.authorization.browser-origin=https://livingdocs.test",
                "livingdocs.github.authorization.callback-uri=https://livingdocs.test/api/v1/integrations/github/authorization/callback",
                "livingdocs.github.authorization.completion-uri=https://livingdocs.test/settings/integrations/github/complete"
        })
@ActiveProfiles("db")
@AutoConfigureMockMvc
class RepositoryConnectionResilienceTests {

    private static final UUID ACTOR = UUID.fromString("15240000-0000-4000-8000-000000000001");
    private static final UUID WORKSPACE = UUID.fromString("15240000-0000-4000-8000-000000000002");
    private static final UUID TENANT = UUID.fromString("15240000-0000-4000-8000-000000000003");
    private static final String INSTALLATION_ID = "15110";
    private static final String REPO_ID = "1463763176";

    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_liv152_resilience")
                    .withUsername("postgres").withPassword("test-only");

    private static final RSAKey KEY = generateKey();
    private static final Path KEYS = fixtureKeys();
    private static final GitHubAppHttpFixture APP = new GitHubAppHttpFixture(KEYS);

    private static final AtomicInteger EVALUATE_CALLS = new AtomicInteger();
    private static final AtomicInteger EVALUATE_STATUS = new AtomicInteger(200);
    private static final AtomicInteger EVALUATE_DELAY_MS = new AtomicInteger(0);
    private static final AtomicReference<String> EVALUATE_OVERRIDE_BODY = new AtomicReference<>();

    private static final AtomicInteger ACCESS_TOKEN_CALLS = new AtomicInteger();
    private static final AtomicInteger ACCESS_TOKEN_FAIL_FIRST_N = new AtomicInteger(0);
    private static final AtomicInteger ACCESS_TOKEN_STATUS = new AtomicInteger(201);
    private static final AtomicInteger ACCESS_TOKEN_DELAY_MS = new AtomicInteger(0);
    private static final AtomicReference<String> ACCESS_TOKEN_OVERRIDE_BODY = new AtomicReference<>();

    private static final AtomicBoolean TX_WAS_ACTIVE_IN_REMOTE_CALL = new AtomicBoolean(false);
    private static final HttpServer UPSTREAM = startUpstream();

    static {
        if (DATABASE != null) {
            DATABASE.start();
            try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), "postgres", "test-only");
                 var statement = connection.createStatement()) {
                statement.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                statement.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                statement.execute("GRANT CONNECT ON DATABASE s02_liv152_resilience TO ld_s02_migrator, ld_s02_app");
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
    private GitHubAuthorizationContextService contexts;

    @Autowired
    private RepositoryConnectionProperties repoProps;

    @Autowired
    private DataSource dataSource;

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
        APP.configure(registry);
        String base = "http://127.0.0.1:" + UPSTREAM.getAddress().getPort();
        registry.add("livingdocs.github.authorization.jwk-set-uri", () -> base + "/.well-known/jwks.json");
        registry.add("livingdocs.github.authorization.s01-base-uri", () -> base);
        registry.add("livingdocs.github.authorization.api-base-uri", () -> base);
        registry.add("livingdocs.github.authorization.oauth-base-uri", () -> base);
        registry.add("livingdocs.github.authorization.state-key-directory", () -> KEYS.resolve("state").toString());
        registry.add("livingdocs.github.authorization.credential-key-directory", () -> KEYS.resolve("credential").toString());
        registry.add("livingdocs.github.authorization.client-secret-path", () -> KEYS.resolve("client-secret").toString());
        registry.add("livingdocs.repository.connection.s01-service-token-uri", () -> base + "/internal/v1/auth/service-tokens");
        registry.add("livingdocs.repository.connection.s01-evaluate-uri", () -> base + "/internal/v1/authorization/evaluate");
        registry.add("livingdocs.repository.connection.s01-workload-secret-path", () -> KEYS.resolve("workload-secret").toString());
        registry.add("livingdocs.repository.connection.max-transient-retries", () -> 1);
    }

    @BeforeEach
    void resetState() {
        APP.permissions.set(GitHubAppHttpFixture.COMPLETE);
        APP.suspension.set("null");
        APP.status.set(200);
        EVALUATE_CALLS.set(0);
        EVALUATE_STATUS.set(200);
        EVALUATE_DELAY_MS.set(0);
        EVALUATE_OVERRIDE_BODY.set(null);
        ACCESS_TOKEN_CALLS.set(0);
        ACCESS_TOKEN_FAIL_FIRST_N.set(0);
        ACCESS_TOKEN_STATUS.set(201);
        ACCESS_TOKEN_DELAY_MS.set(0);
        ACCESS_TOKEN_OVERRIDE_BODY.set(null);
        TX_WAS_ACTIVE_IN_REMOTE_CALL.set(false);
        repoProps.setS01CallTimeout(Duration.ofMillis(2000));
        repoProps.setGithubCallTimeout(Duration.ofMillis(2500));
        repoProps.setMaxTransientRetries(1);
    }

    @AfterEach
    void restoreDefaults() {
        repoProps.setS01CallTimeout(Duration.ofMillis(2000));
        repoProps.setGithubCallTimeout(Duration.ofMillis(2500));
        repoProps.setMaxTransientRetries(1);
    }

    @Test
    void transient503RetriesOnceAndSucceedsWithoutHoldingOpenDatabaseTransaction() throws Exception {
        String userJwt = validUserJwt();
        UUID contextId = authorizedContext(userJwt);
        ACCESS_TOKEN_FAIL_FIRST_N.set(1);

        mvc.perform(post("/api/v1/workspaces/" + WORKSPACE + "/repository-connections")
                        .header("Authorization", "Bearer " + userJwt)
                        .header("X-Correlation-ID", "resilience-retry-ok")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestJson(contextId, INSTALLATION_ID)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("REPOSITORY_CONNECTION_CREATED"))
                .andExpect(jsonPath("$.data.externalRepoId").value(REPO_ID));

        assertEquals(2, ACCESS_TOKEN_CALLS.get());
        assertFalse(TX_WAS_ACTIVE_IN_REMOTE_CALL.get());
    }

    @Test
    void persistentS01OutageStopsAtRetryBudgetAndFailsClosed503() throws Exception {
        String userJwt = validUserJwt();
        UUID contextId = authorizedContext(userJwt);
        EVALUATE_STATUS.set(503);

        try {
            mvc.perform(post("/api/v1/workspaces/" + WORKSPACE + "/repository-connections")
                            .header("Authorization", "Bearer " + userJwt)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestJson(contextId, INSTALLATION_ID)))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("AUTHORIZATION_SERVICE_UNAVAILABLE"));

            assertEquals(2, EVALUATE_CALLS.get());
        } finally {
            contexts.cancel(new GitHubAuthorizationUser(ACTOR, userJwt), contextId, "cleanup");
        }
    }

    @Test
    void stalledS01OrGitHubExceedingDeadlineFailsFast503WithoutPersisting() throws Exception {
        String userJwt = validUserJwt();
        UUID contextId = authorizedContext(userJwt);
        repoProps.setMaxTransientRetries(0);
        repoProps.setS01CallTimeout(Duration.ofMillis(350));
        EVALUATE_DELAY_MS.set(2500);

        try {
            long s01Start = System.nanoTime();
            mvc.perform(post("/api/v1/workspaces/" + WORKSPACE + "/repository-connections")
                            .header("Authorization", "Bearer " + userJwt)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestJson(contextId, INSTALLATION_ID)))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("AUTHORIZATION_SERVICE_UNAVAILABLE"));
            assertTrue(System.nanoTime() - s01Start < 1_800_000_000L);

            EVALUATE_DELAY_MS.set(0);
            repoProps.setGithubCallTimeout(Duration.ofMillis(350));
            ACCESS_TOKEN_DELAY_MS.set(2500);

            long ghStart = System.nanoTime();
            mvc.perform(post("/api/v1/workspaces/" + WORKSPACE + "/repository-connections")
                            .header("Authorization", "Bearer " + userJwt)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestJson(contextId, INSTALLATION_ID)))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("GITHUB_VERIFICATION_UNAVAILABLE"));
            assertTrue(System.nanoTime() - ghStart < 1_800_000_000L);

            try (var conn = dataSource.getConnection()) {
                conn.setAutoCommit(false);
                try (var scope = conn.prepareStatement("select set_config('app.tenant_id', ?, true)")) {
                    scope.setString(1, TENANT.toString());
                    scope.execute();
                }
                try (var q = conn.prepareStatement("select count(*) from repository.repository_connections where workspace_id = ?")) {
                    q.setObject(1, WORKSPACE);
                    try (var rs = q.executeQuery()) {
                        assertTrue(rs.next());
                        assertEquals(0L, rs.getLong(1));
                    }
                }
            }
        } finally {
            contexts.cancel(new GitHubAuthorizationUser(ACTOR, userJwt), contextId, "cleanup");
        }
    }

    @Test
    void nonRetryableDenyAndStaleSelectionNeverRetry() throws Exception {
        String userJwt = validUserJwt();
        UUID contextId = authorizedContext(userJwt);
        try {
            EVALUATE_OVERRIDE_BODY.set("""
                    {"code":"AUTHORIZATION_EVALUATED","message":"Authorization evaluated","data":{
                      "decision":"DENY","reasonCode":"NOT_AUTHORIZED","action":"REPOSITORY_CONNECT",
                      "tenantId":"%s","workspaceId":"%s","repositoryConnectionId":null,
                      "authzRevision":5,"evaluatedAt":"%s","decisionId":"%s"}}
                    """.formatted(TENANT, WORKSPACE, Instant.now(), UUID.randomUUID()));

            mvc.perform(post("/api/v1/workspaces/" + WORKSPACE + "/repository-connections")
                            .header("Authorization", "Bearer " + userJwt)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestJson(contextId, INSTALLATION_ID)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));
            assertEquals(1, EVALUATE_CALLS.get());

            EVALUATE_OVERRIDE_BODY.set(null);
            ACCESS_TOKEN_STATUS.set(403);
            mvc.perform(post("/api/v1/workspaces/" + WORKSPACE + "/repository-connections")
                            .header("Authorization", "Bearer " + userJwt)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestJson(contextId, INSTALLATION_ID)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("GITHUB_INSUFFICIENT_PERMISSIONS"));
            assertEquals(1, ACCESS_TOKEN_CALLS.get());
        } finally {
            contexts.cancel(new GitHubAuthorizationUser(ACTOR, userJwt), contextId, "cleanup");
        }
    }

    @Test
    void upstreamErrorBodiesWithSensitiveTokensAreSanitizedIn503ProblemResponse() throws Exception {
        String userJwt = validUserJwt();
        UUID contextId = authorizedContext(userJwt);
        repoProps.setMaxTransientRetries(0);
        ACCESS_TOKEN_STATUS.set(500);
        ACCESS_TOKEN_OVERRIDE_BODY.set(
                "{\"error\":\"ghs_leakedToken999 BEGIN PRIVATE KEY java.lang.RuntimeException at SecretStore\"}");

        try {
            String response = mvc.perform(post("/api/v1/workspaces/" + WORKSPACE + "/repository-connections")
                            .header("Authorization", "Bearer " + userJwt)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestJson(contextId, INSTALLATION_ID)))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("GITHUB_VERIFICATION_UNAVAILABLE"))
                    .andReturn().getResponse().getContentAsString();

            assertFalse(response.contains("ghs_leakedToken999"));
            assertFalse(response.contains("BEGIN PRIVATE KEY"));
            assertFalse(response.contains("RuntimeException"));
            assertFalse(response.contains("SecretStore"));
        } finally {
            contexts.cancel(new GitHubAuthorizationUser(ACTOR, userJwt), contextId, "cleanup");
        }
    }

    private UUID authorizedContext(String userJwt) {
        var user = new GitHubAuthorizationUser(ACTOR, userJwt);
        var started = contexts.start(user, WORKSPACE, "https://livingdocs.test", "start-res");
        String state = Arrays.stream(URI.create(started.getAuthorizationUrl()).getRawQuery().split("&"))
                .filter(p -> p.startsWith("state=")).findFirst().orElseThrow().substring(6);
        contexts.complete(state, Map.of("__Secure-ld-gh-" + started.getContextId(), started.getCookieNonce()),
                "fixture-code", null, "complete-res");
        return started.getContextId();
    }

    private static String requestJson(UUID contextId, String installationId) {
        return """
                {
                  "authorizationContextId": "%s",
                  "installationId": "%s",
                  "installationPage": 1,
                  "githubRepositoryId": "%s",
                  "repositoryPage": 1
                }
                """.formatted(contextId, installationId, REPO_ID);
    }

    private static String validUserJwt() throws Exception {
        Instant now = Instant.now();
        var jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("liv152-res-key").build(),
                new JWTClaimsSet.Builder()
                        .subject(ACTOR.toString())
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
                    .keyID("liv152-res-key")
                    .build();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static Path fixtureKeys() {
        try {
            Path root = Files.createTempDirectory("liv152-res-keys-");
            for (String purpose : java.util.List.of("state", "credential")) {
                Files.createDirectory(root.resolve(purpose));
                byte[] bytes = new byte[32];
                new SecureRandom().nextBytes(bytes);
                Files.writeString(root.resolve(purpose).resolve("v1.key"), Base64.getEncoder().encodeToString(bytes));
            }
            Files.writeString(root.resolve("client-secret"), "liv152-fixture-client-secret-only");
            Files.writeString(root.resolve("workload-secret"), "liv152-fixture-workload-secret");
            return root;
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
                if (TransactionSynchronizationManager.isActualTransactionActive()) {
                    TX_WAS_ACTIVE_IN_REMOTE_CALL.set(true);
                }
                String body = """
                        {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                          "identityId":"%s","tenantId":"%s","authzRevision":5,"evaluatedAt":"%s",
                          "tenantRoles":[],"tenantPermissions":[],"workspaceGrants":[{
                            "workspaceId":"%s","roles":["DEVELOPER"],"permissions":["WORKSPACE_VIEW","REPOSITORY_CONNECT"],
                            "repositoryIds":[]}]}}
                        """.formatted(ACTOR, TENANT, Instant.now(), WORKSPACE);
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(bytes);
                }
            });
            server.createContext("/internal/v1/auth/service-tokens", exchange -> {
                byte[] bytes = "{\"code\":\"SERVICE_TOKEN_ISSUED\",\"message\":\"Service token issued\",\"data\":{\"accessToken\":\"svc-jwt-resilience\",\"tokenType\":\"Bearer\",\"expiresIn\":45}}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(bytes);
                }
            });
            server.createContext("/internal/v1/authorization/evaluate", exchange -> {
                if (TransactionSynchronizationManager.isActualTransactionActive()) {
                    TX_WAS_ACTIVE_IN_REMOTE_CALL.set(true);
                }
                EVALUATE_CALLS.incrementAndGet();
                int delay = EVALUATE_DELAY_MS.get();
                if (delay > 0) {
                    try {
                        Thread.sleep(delay);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                int status = EVALUATE_STATUS.get();
                String body = EVALUATE_OVERRIDE_BODY.get();
                if (body == null) {
                    body = """
                            {"code":"AUTHORIZATION_EVALUATED","message":"Authorization evaluated","data":{
                              "decision":"ALLOW","reasonCode":null,"action":"REPOSITORY_CONNECT",
                              "tenantId":"%s","workspaceId":"%s","repositoryConnectionId":null,
                              "authzRevision":5,"evaluatedAt":"%s","decisionId":"%s"}}
                            """.formatted(TENANT, WORKSPACE, Instant.now(), UUID.randomUUID());
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", status == 200 ? "application/json" : "application/problem+json");
                exchange.sendResponseHeaders(status, bytes.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(bytes);
                }
            });
            server.createContext("/login/oauth/access_token", exchange -> {
                byte[] bytes = "{\"access_token\":\"ghu_liv152ResilienceToken123\",\"expires_in\":28800,\"scope\":\"\",\"token_type\":\"bearer\"}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(bytes);
                }
            });
            server.createContext("/user/installations", exchange -> {
                String path = exchange.getRequestURI().getPath();
                String body = path.endsWith("/repositories")
                        ? "{\"total_count\":1,\"repositories\":[{\"id\":1463763176,\"full_name\":\"fixture-owner/livingdocs\",\"permissions\":{\"pull\":true}}]}"
                        : "{\"total_count\":1,\"installations\":[{\"id\":15110,\"app_id\":151,\"account\":{\"id\":15120,\"login\":\"fixture-owner\"},\"repository_selection\":\"selected\",\"suspended_at\":null}]}";
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(bytes);
                }
            });
            server.createContext("/user", exchange -> {
                byte[] bytes = "{\"id\":15201,\"login\":\"livingdocs-fixture-user\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(bytes);
                }
            });
            server.createContext("/app/installations/15110/access_tokens", exchange -> {
                if (TransactionSynchronizationManager.isActualTransactionActive()) {
                    TX_WAS_ACTIVE_IN_REMOTE_CALL.set(true);
                }
                int call = ACCESS_TOKEN_CALLS.incrementAndGet();
                int delay = ACCESS_TOKEN_DELAY_MS.get();
                if (delay > 0) {
                    try {
                        Thread.sleep(delay);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                int status = call <= ACCESS_TOKEN_FAIL_FIRST_N.get() ? 503 : ACCESS_TOKEN_STATUS.get();
                String body = ACCESS_TOKEN_OVERRIDE_BODY.get();
                if (body == null) {
                    body = status == 201
                            ? "{\"token\":\"ghs_liv152ResilienceScoped123\",\"expires_at\":\""
                            + Instant.now().plusSeconds(600) + "\",\"permissions\":{\"contents\":\"read\",\"pull_requests\":\"read\",\"metadata\":\"read\"}}"
                            : "{\"message\":\"upstream failure\"}";
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(bytes);
                }
            });
            server.createContext("/app", APP::handle);
            server.createContext("/installation/repositories", exchange -> {
                byte[] bytes = "{\"total_count\":1,\"repositories\":[{\"id\":1463763176,\"node_id\":\"R_kgDOFixture\",\"full_name\":\"fixture-owner/livingdocs\",\"default_branch\":\"main\"}]}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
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
}
