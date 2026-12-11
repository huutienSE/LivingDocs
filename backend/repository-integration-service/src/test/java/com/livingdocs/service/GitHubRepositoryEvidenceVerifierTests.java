package com.livingdocs.service;

import static org.junit.jupiter.api.Assertions.*;

import com.livingdocs.RepositoryIntegrationServiceApplication;
import com.livingdocs.config.GitHubAuthorizationProperties;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.support.GitHubAppHttpFixture;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Public GitHubRepositoryEvidenceVerifier seam with real PostgreSQL contexts and controlled GitHub HTTP (D03). */
@SpringBootTest(
        classes = RepositoryIntegrationServiceApplication.class,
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
class GitHubRepositoryEvidenceVerifierTests {

    private static final UUID ACTOR = UUID.fromString("15220000-0000-4000-8000-000000000001");
    private static final UUID WORKSPACE = UUID.fromString("15220000-0000-4000-8000-000000000002");
    private static final UUID TENANT = UUID.fromString("15220000-0000-4000-8000-000000000003");
    private static final String INSTALLATION_ID = "15110";
    private static final String REPOSITORY_ID = "1463763176";
    private static final GitHubAuthorizationUser USER = new GitHubAuthorizationUser(ACTOR, "fixture-user-jwt");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_liv152_gh")
                    .withUsername("postgres").withPassword("test-only");

    private static final AtomicReference<UUID> S01_TENANT = new AtomicReference<>(TENANT);
    private static final AtomicReference<UUID> S01_ACTOR = new AtomicReference<>(ACTOR);
    private static final AtomicReference<UUID> S01_WORKSPACE = new AtomicReference<>(WORKSPACE);
    private static final AtomicReference<String> INSTALLATIONS_JSON = new AtomicReference<>();
    private static final AtomicReference<String> REPOSITORIES_JSON = new AtomicReference<>();
    private static final AtomicReference<String> INSTALLATION_REPOS_JSON = new AtomicReference<>();
    private static final AtomicInteger ACCESS_TOKEN_STATUS = new AtomicInteger(201);
    private static final AtomicInteger ACCESS_TOKEN_CALLS = new AtomicInteger();
    private static final AtomicReference<JsonNode> CAPTURED_TOKEN_REQUEST = new AtomicReference<>();

    private static final Path KEYS = fixtureKeys();
    private static final GitHubAppHttpFixture APP = new GitHubAppHttpFixture(KEYS);
    private static final HttpServer UPSTREAM = startUpstream();

    static {
        if (DATABASE != null) {
            DATABASE.start();
            try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), "postgres", "test-only");
                 var statement = connection.createStatement()) {
                statement.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                statement.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                statement.execute("GRANT CONNECT ON DATABASE s02_liv152_gh TO ld_s02_migrator, ld_s02_app");
                statement.execute("CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator");
                statement.execute("GRANT USAGE ON SCHEMA repository TO ld_s02_app");
            } catch (SQLException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    @Autowired
    private GitHubRepositoryEvidenceVerifier verifier;

    @Autowired
    private GitHubAuthorizationContextService contexts;

    @Autowired
    private GitHubAuthorizationProperties properties;

    @Autowired
    private jakarta.persistence.EntityManager entityManager;

    @Autowired
    private PlatformTransactionManager transactionManager;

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
        registry.add("livingdocs.github.authorization.s01-base-uri", () -> base);
        registry.add("livingdocs.github.authorization.api-base-uri", () -> base);
        registry.add("livingdocs.github.authorization.oauth-base-uri", () -> base);
        registry.add("livingdocs.github.authorization.state-key-directory", () -> KEYS.resolve("state").toString());
        registry.add("livingdocs.github.authorization.credential-key-directory", () -> KEYS.resolve("credential").toString());
        registry.add("livingdocs.github.authorization.client-secret-path", () -> KEYS.resolve("client-secret").toString());
        registry.add("livingdocs.repository.connection.max-transient-retries", () -> 0);
    }

    @BeforeEach
    void resetFixtures() {
        S01_TENANT.set(TENANT);
        S01_ACTOR.set(ACTOR);
        S01_WORKSPACE.set(WORKSPACE);
        properties.setContextTtl(Duration.ofMinutes(15));
        properties.setClientId("Iv1.fixture151");
        APP.permissions.set(GitHubAppHttpFixture.COMPLETE);
        APP.suspension.set("null");
        APP.status.set(200);
        APP.probes.set(0);
        INSTALLATIONS_JSON.set(null);
        REPOSITORIES_JSON.set(null);
        INSTALLATION_REPOS_JSON.set(null);
        ACCESS_TOKEN_STATUS.set(201);
        ACCESS_TOKEN_CALLS.set(0);
        CAPTURED_TOKEN_REQUEST.set(null);
    }

    @AfterEach
    void restoreConfig() {
        S01_TENANT.set(TENANT);
        S01_ACTOR.set(ACTOR);
        S01_WORKSPACE.set(WORKSPACE);
        properties.setClientId("Iv1.fixture151");
        properties.setContextTtl(Duration.ofMinutes(15));
    }

    @Test
    void missingCrossTenantCrossActorOrCrossWorkspaceContextReturns404() {
        UUID authorized = startAndAuthorizeContext();

        var missing = assertThrows(RepositoryConnectionException.class,
                () -> verifier.verify(USER, TENANT, WORKSPACE, UUID.randomUUID(), INSTALLATION_ID, 1, REPOSITORY_ID, 1, "c-missing"));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_CONTEXT_NOT_FOUND, missing.getError());

        var otherTenant = assertThrows(RepositoryConnectionException.class,
                () -> verifier.verify(USER, UUID.randomUUID(), WORKSPACE, authorized, INSTALLATION_ID, 1, REPOSITORY_ID, 1, "c-tenant"));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_CONTEXT_NOT_FOUND, otherTenant.getError());

        var otherActor = assertThrows(RepositoryConnectionException.class,
                () -> verifier.verify(new GitHubAuthorizationUser(UUID.randomUUID(), "other"), TENANT, WORKSPACE, authorized, INSTALLATION_ID, 1, REPOSITORY_ID, 1, "c-actor"));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_CONTEXT_NOT_FOUND, otherActor.getError());

        var otherWorkspace = assertThrows(RepositoryConnectionException.class,
                () -> verifier.verify(USER, TENANT, UUID.randomUUID(), authorized, INSTALLATION_ID, 1, REPOSITORY_ID, 1, "c-ws"));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_CONTEXT_NOT_FOUND, otherWorkspace.getError());

        contexts.cancel(USER, authorized, "cleanup");
    }

    @Test
    void pendingExpiredConsumedAndConfigChangedContextsReturn409() throws Exception {
        var pending = contexts.start(USER, WORKSPACE, "https://livingdocs.test", "start-pending");
        var notReady = assertThrows(RepositoryConnectionException.class,
                () -> verifier.verify(USER, TENANT, WORKSPACE, pending.getContextId(), INSTALLATION_ID, 1, REPOSITORY_ID, 1, "c-pending"));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_CONTEXT_NOT_READY, notReady.getError());

        contexts.cancel(USER, pending.getContextId(), "cancel-pending");
        var cancelled = assertThrows(RepositoryConnectionException.class,
                () -> verifier.verify(USER, TENANT, WORKSPACE, pending.getContextId(), INSTALLATION_ID, 1, REPOSITORY_ID, 1, "c-cancelled"));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_CONTEXT_CONSUMED, cancelled.getError());

        UUID authorized = startAndAuthorizeContext();
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            entityManager.createNativeQuery("select set_config('app.tenant_id', :tenant, true)")
                    .setParameter("tenant", TENANT.toString()).getSingleResult();
            int updated = entityManager.createNativeQuery("""
                    update repository.github_authorization_contexts
                    set status='CONSUMED', secret_payload=null, consumed_at=statement_timestamp()
                    where context_id=:id and tenant_id=:tenant
                    """)
                    .setParameter("id", authorized).setParameter("tenant", TENANT).executeUpdate();
            assertEquals(1, updated);
        });
        var consumed = assertThrows(RepositoryConnectionException.class,
                () -> verifier.verify(USER, TENANT, WORKSPACE, authorized, INSTALLATION_ID, 1, REPOSITORY_ID, 1, "c-consumed"));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_CONTEXT_CONSUMED, consumed.getError());

        UUID expiring = startAndAuthorizeContext();
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            entityManager.createNativeQuery("select set_config('app.tenant_id', :tenant, true)")
                    .setParameter("tenant", TENANT.toString()).getSingleResult();
            int updated = entityManager.createNativeQuery("""
                    update repository.github_authorization_contexts
                    set expires_at=created_at + interval '1 microsecond'
                    where context_id=:id and tenant_id=:tenant and status='AUTHORIZED'
                    """)
                    .setParameter("id", expiring).setParameter("tenant", TENANT).executeUpdate();
            assertEquals(1, updated);
        });
        var expired = assertThrows(RepositoryConnectionException.class,
                () -> verifier.verify(USER, TENANT, WORKSPACE, expiring, INSTALLATION_ID, 1, REPOSITORY_ID, 1, "c-expired"));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_CONTEXT_EXPIRED, expired.getError());
        contexts.cancel(USER, expiring, "cleanup-expired");

        UUID configBound = startAndAuthorizeContext();
        properties.setClientId("Iv1.changed152");
        var changed = assertThrows(RepositoryConnectionException.class,
                () -> verifier.verify(USER, TENANT, WORKSPACE, configBound, INSTALLATION_ID, 1, REPOSITORY_ID, 1, "c-cfg"));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_CONFIGURATION_CHANGED, changed.getError());
        properties.setClientId("Iv1.fixture151");
        contexts.cancel(USER, configBound, "cleanup-cfg");
    }

    @Test
    void staleInstallationOrRepositoryPageIsRejected409BeforeScopedTokenProbe() {
        UUID authorized = startAndAuthorizeContext();
        try {
            var wrongInstall = assertThrows(RepositoryConnectionException.class,
                    () -> verifier.verify(USER, TENANT, WORKSPACE, authorized, "99999", 1, REPOSITORY_ID, 1, "c-stale-inst"));
            assertEquals(RepositoryConnectionError.INSTALLATION_SELECTION_CHANGED, wrongInstall.getError());
            assertEquals(0, APP.probes.get());
            assertEquals(0, ACCESS_TOKEN_CALLS.get());

            var wrongRepo = assertThrows(RepositoryConnectionException.class,
                    () -> verifier.verify(USER, TENANT, WORKSPACE, authorized, INSTALLATION_ID, 1, "987654321", 1, "c-stale-repo"));
            assertEquals(RepositoryConnectionError.REPOSITORY_SELECTION_CHANGED, wrongRepo.getError());
            assertEquals(0, ACCESS_TOKEN_CALLS.get());

            REPOSITORIES_JSON.set("""
                    {"total_count":1,"repositories":[{"id":1463763176,"full_name":"fixture-owner/livingdocs","permissions":{"pull":false}}]}
                    """);
            var noPull = assertThrows(RepositoryConnectionException.class,
                    () -> verifier.verify(USER, TENANT, WORKSPACE, authorized, INSTALLATION_ID, 1, REPOSITORY_ID, 1, "c-no-pull"));
            assertEquals(RepositoryConnectionError.REPOSITORY_SELECTION_CHANGED, noPull.getError());
            assertEquals(0, ACCESS_TOKEN_CALLS.get());
        } finally {
            contexts.cancel(USER, authorized, "cleanup");
        }
    }

    @Test
    void suspendedOrInsufficientPermissionsInstallationIsRejected() {
        UUID authorized = startAndAuthorizeContext();
        try {
            APP.suspension.set("\"2026-12-01T00:00:00Z\"");
            var suspended = assertThrows(RepositoryConnectionException.class,
                    () -> verifier.verify(USER, TENANT, WORKSPACE, authorized, INSTALLATION_ID, 1, REPOSITORY_ID, 1, "c-suspended"));
            assertEquals(RepositoryConnectionError.GITHUB_INSTALLATION_SUSPENDED, suspended.getError());
            assertEquals(0, ACCESS_TOKEN_CALLS.get());

            APP.suspension.set("null");
            APP.permissions.set("{\"metadata\":\"read\",\"contents\":\"read\"}");
            var insufficient = assertThrows(RepositoryConnectionException.class,
                    () -> verifier.verify(USER, TENANT, WORKSPACE, authorized, INSTALLATION_ID, 1, REPOSITORY_ID, 1, "c-insuff"));
            assertEquals(RepositoryConnectionError.GITHUB_INSUFFICIENT_PERMISSIONS, insufficient.getError());
            assertEquals(0, ACCESS_TOKEN_CALLS.get());

            APP.permissions.set(GitHubAppHttpFixture.COMPLETE);
            ACCESS_TOKEN_STATUS.set(422);
            var tokenDenied = assertThrows(RepositoryConnectionException.class,
                    () -> verifier.verify(USER, TENANT, WORKSPACE, authorized, INSTALLATION_ID, 1, REPOSITORY_ID, 1, "c-422"));
            assertEquals(RepositoryConnectionError.GITHUB_INSUFFICIENT_PERMISSIONS, tokenDenied.getError());
            assertEquals(1, ACCESS_TOKEN_CALLS.get());
        } finally {
            contexts.cancel(USER, authorized, "cleanup");
        }
    }

    @Test
    void mismatchedProviderRepositoryIdReturns409RepositoryIdentityMismatch() {
        UUID authorized = startAndAuthorizeContext();
        try {
            INSTALLATION_REPOS_JSON.set("""
                    {"total_count":1,"repositories":[{"id":999999999,"full_name":"fixture-owner/other","default_branch":"main"}]}
                    """);

            var mismatch = assertThrows(RepositoryConnectionException.class,
                    () -> verifier.verify(USER, TENANT, WORKSPACE, authorized, INSTALLATION_ID, 1, REPOSITORY_ID, 1, "c-mismatch"));
            assertEquals(RepositoryConnectionError.REPOSITORY_IDENTITY_MISMATCH, mismatch.getError());
        } finally {
            contexts.cancel(USER, authorized, "cleanup");
        }
    }

    @Test
    void verifiedEvidenceUsesScopedTokenAndProviderDerivedMetadata() {
        UUID authorized = startAndAuthorizeContext();
        try {
            INSTALLATION_REPOS_JSON.set("""
                    {"total_count":1,"repositories":[{"id":1463763176,"full_name":"fixture-owner/canonical-repo","default_branch":"develop"}]}
                    """);

            var evidence = verifier.verify(USER, TENANT, WORKSPACE, authorized, INSTALLATION_ID, 1, REPOSITORY_ID, 1, "c-ok");

            assertEquals(authorized, evidence.getAuthorizationContextId());
            assertEquals(INSTALLATION_ID, evidence.getInstallationId());
            assertEquals(REPOSITORY_ID, evidence.getExternalRepoId());
            assertEquals("fixture-owner/canonical-repo", evidence.getRepositoryFullName());
            assertEquals("develop", evidence.getDefaultBranch());
            assertEquals("fixture.pem", evidence.getCredentialRef());
            assertFalse(evidence.getCredentialRef().contains("ghs_"));

            JsonNode tokenReq = CAPTURED_TOKEN_REQUEST.get();
            assertNotNull(tokenReq);
            assertEquals(1, tokenReq.path("repository_ids").size());
            assertEquals(1463763176L, tokenReq.path("repository_ids").get(0).asLong());
            assertEquals("read", tokenReq.path("permissions").path("contents").asString());
            assertEquals("read", tokenReq.path("permissions").path("pull_requests").asString());
        } finally {
            contexts.cancel(USER, authorized, "cleanup");
        }
    }

    private UUID startAndAuthorizeContext() {
        var started = contexts.start(USER, WORKSPACE, "https://livingdocs.test", "start-ctx");
        String state = Arrays.stream(URI.create(started.getAuthorizationUrl()).getRawQuery().split("&"))
                .filter(p -> p.startsWith("state=")).findFirst().orElseThrow().substring(6);
        contexts.complete(state, Map.of("__Secure-ld-gh-" + started.getContextId(), started.getCookieNonce()),
                "fixture-code", null, "complete-ctx");
        return started.getContextId();
    }

    private static Path fixtureKeys() {
        try {
            Path root = Files.createTempDirectory("liv152-gh-keys-");
            for (String purpose : java.util.List.of("state", "credential")) {
                Files.createDirectory(root.resolve(purpose));
                byte[] bytes = new byte[32];
                new SecureRandom().nextBytes(bytes);
                Files.writeString(root.resolve(purpose).resolve("v1.key"), Base64.getEncoder().encodeToString(bytes));
            }
            Files.writeString(root.resolve("client-secret"), "liv152-fixture-client-secret-only");
            return root;
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static HttpServer startUpstream() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/v1/users/me/access-context", exchange -> {
                String body = """
                        {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                          "identityId":"%s","tenantId":"%s","authzRevision":1,"evaluatedAt":"%s",
                          "tenantRoles":[],"tenantPermissions":[],"workspaceGrants":[{
                            "workspaceId":"%s","roles":["DEVELOPER"],"permissions":["WORKSPACE_VIEW"],"repositoryIds":[]}]}}
                        """.formatted(S01_ACTOR.get(), S01_TENANT.get(), Instant.now(), S01_WORKSPACE.get());
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(bytes);
                }
            });
            server.createContext("/login/oauth/access_token", exchange -> {
                byte[] bytes = "{\"access_token\":\"ghu_liv152FixtureOnlyToken123\",\"expires_in\":28800,\"scope\":\"\",\"token_type\":\"bearer\"}"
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
                        ? (REPOSITORIES_JSON.get() != null ? REPOSITORIES_JSON.get()
                        : "{\"total_count\":1,\"repositories\":[{\"id\":1463763176,\"full_name\":\"fixture-owner/livingdocs\",\"permissions\":{\"pull\":true}}]}")
                        : (INSTALLATIONS_JSON.get() != null ? INSTALLATIONS_JSON.get()
                        : "{\"total_count\":1,\"installations\":[{\"id\":15110,\"app_id\":151,\"account\":{\"id\":15120,\"login\":\"fixture-owner\"},\"repository_selection\":\"selected\",\"suspended_at\":null}]}");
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
                ACCESS_TOKEN_CALLS.incrementAndGet();
                byte[] reqBytes = exchange.getRequestBody().readAllBytes();
                if (reqBytes.length > 0) {
                    CAPTURED_TOKEN_REQUEST.set(JSON.readTree(reqBytes));
                }
                int status = ACCESS_TOKEN_STATUS.get();
                String body = status == 201
                        ? "{\"token\":\"ghs_liv152ScopedFixtureToken123\",\"expires_at\":\""
                        + Instant.now().plusSeconds(600) + "\",\"permissions\":{\"contents\":\"read\",\"pull_requests\":\"read\",\"metadata\":\"read\"}}"
                        : "{\"message\":\"Insufficient permissions\"}";
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(bytes);
                }
            });
            server.createContext("/app", APP::handle);
            server.createContext("/installation/repositories", exchange -> {
                String body = INSTALLATION_REPOS_JSON.get() != null ? INSTALLATION_REPOS_JSON.get()
                        : "{\"total_count\":1,\"repositories\":[{\"id\":1463763176,\"node_id\":\"R_kgDOFixture\",\"full_name\":\"fixture-owner/livingdocs\",\"default_branch\":\"main\"}]}";
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(bytes);
                }
            });
            server.start();
            return server;
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
