package com.livingdocs.client;

import static org.junit.jupiter.api.Assertions.*;

import com.livingdocs.RepositoryIntegrationServiceApplication;
import com.livingdocs.config.RepositoryConnectionProperties;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.service.S01RepositoryConnectAuthority;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Public S01RepositoryConnectAuthority seam against controlled S01 API-038, service-tokens and API-039 HTTP (D02). */
@SpringBootTest(
        classes = RepositoryIntegrationServiceApplication.class,
        properties = {
                "spring.config.import=",
                "livingdocs.github.authorization.allow-local-http=true"
        })
@ActiveProfiles("db")
class S01RepositoryConnectAuthorityTests {

    private static final UUID ACTOR = UUID.fromString("15210000-0000-4000-8000-000000000001");
    private static final UUID WORKSPACE = UUID.fromString("15210000-0000-4000-8000-000000000002");
    private static final UUID TENANT = UUID.fromString("15210000-0000-4000-8000-000000000003");
    private static final UUID DECISION_ID = UUID.fromString("15210000-0000-4000-8000-000000000004");
    private static final String RAW_USER_JWT = "header.payload.rawUserJwtFixture152";
    private static final String WORKLOAD_SECRET = "s02-workload-secret-liv152-only";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_liv152_s01auth")
                    .withUsername("postgres").withPassword("test-only");

    private static final AtomicInteger ACCESS_CONTEXT_CALLS = new AtomicInteger();
    private static final AtomicInteger SERVICE_TOKEN_CALLS = new AtomicInteger();
    private static final AtomicInteger EVALUATE_CALLS = new AtomicInteger();

    private static final AtomicInteger ACCESS_CONTEXT_STATUS = new AtomicInteger(200);
    private static final AtomicInteger SERVICE_TOKEN_STATUS = new AtomicInteger(200);
    private static final AtomicInteger EVALUATE_STATUS = new AtomicInteger(200);

    private static final AtomicReference<String> ACCESS_CONTEXT_BODY = new AtomicReference<>();
    private static final AtomicReference<String> SERVICE_TOKEN_BODY = new AtomicReference<>();
    private static final AtomicReference<String> EVALUATE_BODY = new AtomicReference<>();

    private static final AtomicReference<String> CAPTURED_ACCESS_BEARER = new AtomicReference<>();
    private static final AtomicReference<String> CAPTURED_ACCESS_CORRELATION = new AtomicReference<>();
    private static final AtomicReference<String> CAPTURED_TOKEN_BASIC = new AtomicReference<>();
    private static final AtomicReference<JsonNode> CAPTURED_TOKEN_REQUEST = new AtomicReference<>();
    private static final AtomicReference<String> CAPTURED_EVAL_USER_AUTH = new AtomicReference<>();
    private static final AtomicReference<String> CAPTURED_EVAL_SERVICE_ASSERTION = new AtomicReference<>();
    private static final AtomicReference<JsonNode> CAPTURED_EVAL_REQUEST = new AtomicReference<>();

    private static final Path SECRET_FILE = writeSecretFile();
    private static final HttpServer S01 = startS01Server();

    static {
        if (DATABASE != null) {
            DATABASE.start();
            try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), "postgres", "test-only");
                 var statement = connection.createStatement()) {
                statement.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                statement.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                statement.execute("GRANT CONNECT ON DATABASE s02_liv152_s01auth TO ld_s02_migrator, ld_s02_app");
                statement.execute("CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator");
                statement.execute("GRANT USAGE ON SCHEMA repository TO ld_s02_app");
            } catch (SQLException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    @Autowired
    private S01RepositoryConnectAuthority authority;

    @Autowired
    private RepositoryConnectionProperties properties;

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
        String base = "http://127.0.0.1:" + S01.getAddress().getPort();
        registry.add("livingdocs.github.authorization.s01-base-uri", () -> base);
        registry.add("livingdocs.repository.connection.s01-service-token-uri", () -> base + "/internal/v1/auth/service-tokens");
        registry.add("livingdocs.repository.connection.s01-evaluate-uri", () -> base + "/internal/v1/authorization/evaluate");
        registry.add("livingdocs.repository.connection.s01-workload-secret-path", SECRET_FILE::toString);
        registry.add("livingdocs.repository.connection.max-transient-retries", () -> 0);
    }

    @BeforeEach
    void resetServer() {
        ACCESS_CONTEXT_CALLS.set(0);
        SERVICE_TOKEN_CALLS.set(0);
        EVALUATE_CALLS.set(0);
        ACCESS_CONTEXT_STATUS.set(200);
        SERVICE_TOKEN_STATUS.set(200);
        EVALUATE_STATUS.set(200);
        ACCESS_CONTEXT_BODY.set(null);
        SERVICE_TOKEN_BODY.set(null);
        EVALUATE_BODY.set(null);
        CAPTURED_ACCESS_BEARER.set(null);
        CAPTURED_ACCESS_CORRELATION.set(null);
        CAPTURED_TOKEN_BASIC.set(null);
        CAPTURED_TOKEN_REQUEST.set(null);
        CAPTURED_EVAL_USER_AUTH.set(null);
        CAPTURED_EVAL_SERVICE_ASSERTION.set(null);
        CAPTURED_EVAL_REQUEST.set(null);
        properties.setS01WorkloadSecretPath(SECRET_FILE.toString());
    }

    @Autowired private S01RepositoryConnectAuthorityClient scopedAuthority;
    @Test void trackedBranchAssertionsBindActionAndRepository() {
        UUID repo=UUID.randomUUID();
        for(String action:java.util.List.of("TRACKED_BRANCH_READ","TRACKED_BRANCH_CONFIGURE")) {
            EVALUATE_BODY.set("""
                {"code":"AUTHORIZATION_EVALUATED","data":{"decision":"ALLOW","action":"%s",
                 "tenantId":"%s","workspaceId":"%s","repositoryConnectionId":"%s",
                 "authzRevision":12,"evaluatedAt":"%s","decisionId":"%s"}}
                """.formatted(action,TENANT,WORKSPACE,repo,Instant.now(),DECISION_ID));
            scopedAuthority.authorizeRepository(new GitHubAuthorizationUser(ACTOR,RAW_USER_JWT),TENANT,WORKSPACE,repo,action,"corr-tracked");
            assertEquals(action,CAPTURED_TOKEN_REQUEST.get().path("action").asString());
            assertEquals(repo.toString(),CAPTURED_TOKEN_REQUEST.get().path("repositoryConnectionId").asString());
            assertEquals(repo.toString(),CAPTURED_EVAL_REQUEST.get().path("repositoryConnectionId").asString());
        }
        assertThrows(RepositoryConnectionException.class,()->scopedAuthority.authorizeRepository(
                new GitHubAuthorizationUser(ACTOR,RAW_USER_JWT),TENANT,WORKSPACE,UUID.randomUUID(),"TRACKED_BRANCH_READ","corr-mismatch"));
    }

    @Test
    void authorizesRepositoryConnectWithoutPreExistingVerifiedRepositoryGrant() throws Exception {
        var user = new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT);

        var decision = authority.authorize(user, WORKSPACE, "corr-s01-allow");

        assertEquals(ACTOR, decision.getActorIdentityId());
        assertEquals(TENANT, decision.getTenantId());
        assertEquals(WORKSPACE, decision.getWorkspaceId());
        assertEquals(12L, decision.getAuthzRevision());
        assertEquals(DECISION_ID, decision.getDecisionId());

        assertEquals(1, ACCESS_CONTEXT_CALLS.get());
        assertEquals("Bearer " + RAW_USER_JWT, CAPTURED_ACCESS_BEARER.get());
        assertEquals("corr-s01-allow", CAPTURED_ACCESS_CORRELATION.get());

        assertEquals(1, SERVICE_TOKEN_CALLS.get());
        String expectedBasic = "Basic " + Base64.getEncoder().encodeToString(("s02:" + WORKLOAD_SECRET).getBytes(StandardCharsets.UTF_8));
        assertEquals(expectedBasic, CAPTURED_TOKEN_BASIC.get());
        String expectedSha256 = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(RAW_USER_JWT.getBytes(StandardCharsets.US_ASCII)));
        JsonNode tokenBody = CAPTURED_TOKEN_REQUEST.get();
        assertEquals("livingdocs-s01-internal", tokenBody.path("audience").asString());
        assertEquals("authorization:evaluate", tokenBody.path("operation").asString());
        assertEquals("POST", tokenBody.path("method").asString());
        assertEquals("/internal/v1/authorization/evaluate", tokenBody.path("path").asString());
        assertEquals(TENANT.toString(), tokenBody.path("tenantId").asString());
        assertEquals(WORKSPACE.toString(), tokenBody.path("workspaceId").asString());
        assertEquals("REPOSITORY_CONNECT", tokenBody.path("action").asString());
        assertEquals(expectedSha256, tokenBody.path("actorTokenSha256").asString());
        assertTrue(tokenBody.path("repositoryConnectionId").isMissingNode() || tokenBody.path("repositoryConnectionId").isNull());

        assertEquals(1, EVALUATE_CALLS.get());
        assertEquals("Bearer " + RAW_USER_JWT, CAPTURED_EVAL_USER_AUTH.get());
        assertEquals("Bearer s02-service-jwt-fixture", CAPTURED_EVAL_SERVICE_ASSERTION.get());
        JsonNode evalBody = CAPTURED_EVAL_REQUEST.get();
        assertEquals("REPOSITORY_CONNECT", evalBody.path("action").asString());
        assertEquals(TENANT.toString(), evalBody.path("tenantId").asString());
        assertEquals(WORKSPACE.toString(), evalBody.path("workspaceId").asString());
        assertTrue(evalBody.path("repositoryConnectionId").isMissingNode() || evalBody.path("repositoryConnectionId").isNull());
    }

    @Test
    void api038UnauthorizedStopsBeforeServiceTokenAndEvaluate() {
        ACCESS_CONTEXT_STATUS.set(401);
        ACCESS_CONTEXT_BODY.set("{\"code\":\"UNAUTHENTICATED\"}");

        var ex = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorize(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-401-38"));

        assertEquals(RepositoryConnectionError.UNAUTHENTICATED, ex.getError());
        assertEquals(0, SERVICE_TOKEN_CALLS.get());
        assertEquals(0, EVALUATE_CALLS.get());
    }

    @Test
    void api039UnauthorizedMapsTo401Unauthenticated() {
        EVALUATE_STATUS.set(401);
        EVALUATE_BODY.set("{\"code\":\"UNAUTHENTICATED\"}");

        var ex = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorize(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-401-39"));

        assertEquals(RepositoryConnectionError.UNAUTHENTICATED, ex.getError());
    }

    @Test
    void missingTenantOrWorkspaceGrantInApi038Fails403WithoutEvaluate() {
        ACCESS_CONTEXT_BODY.set("""
                {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                  "identityId":"%s","tenantId":null,"authzRevision":1,"evaluatedAt":"%s",
                  "tenantRoles":[],"tenantPermissions":[],"workspaceGrants":[]}}
                """.formatted(ACTOR, Instant.now()));

        var ex = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorize(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-no-tenant"));

        assertEquals(RepositoryConnectionError.FORBIDDEN_SCOPE, ex.getError());
        assertEquals(0, SERVICE_TOKEN_CALLS.get());
        assertEquals(0, EVALUATE_CALLS.get());

        ACCESS_CONTEXT_BODY.set("""
                {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                  "identityId":"%s","tenantId":"%s","authzRevision":1,"evaluatedAt":"%s",
                  "tenantRoles":[],"tenantPermissions":[],"workspaceGrants":[]}}
                """.formatted(ACTOR, TENANT, Instant.now()));

        var missingWorkspace = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorize(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-no-ws"));
        assertEquals(RepositoryConnectionError.FORBIDDEN_SCOPE, missingWorkspace.getError());
        assertEquals(0, SERVICE_TOKEN_CALLS.get());
    }

    @Test
    void api039ExplicitDenyMapsTo403ForbiddenScope() {
        EVALUATE_BODY.set("""
                {"code":"AUTHORIZATION_EVALUATED","message":"Authorization evaluated","data":{
                  "decision":"DENY","reasonCode":"NOT_AUTHORIZED","action":"REPOSITORY_CONNECT",
                  "tenantId":"%s","workspaceId":"%s","repositoryConnectionId":null,
                  "authzRevision":12,"evaluatedAt":"%s","decisionId":"%s"}}
                """.formatted(TENANT, WORKSPACE, Instant.now(), DECISION_ID));

        var ex = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorize(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-deny"));

        assertEquals(RepositoryConnectionError.FORBIDDEN_SCOPE, ex.getError());
        assertEquals(1, EVALUATE_CALLS.get());
    }

    @Test
    void api038StaleOrUnavailableFailsClosedAs503() {
        ACCESS_CONTEXT_BODY.set("""
                {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                  "identityId":"%s","tenantId":"%s","authzRevision":1,"evaluatedAt":"%s",
                  "tenantRoles":[],"tenantPermissions":[],"workspaceGrants":[{
                    "workspaceId":"%s","roles":["DEVELOPER"],"permissions":["WORKSPACE_VIEW"],"repositoryIds":[]}]}}
                """.formatted(ACTOR, TENANT, Instant.now().minusSeconds(120), WORKSPACE));

        var stale = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorize(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-stale-38"));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE, stale.getError());

        ACCESS_CONTEXT_BODY.set(null);
        ACCESS_CONTEXT_STATUS.set(503);
        var unavailable = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorize(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-503-38"));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE, unavailable.getError());
    }

    @Test
    void missingWorkloadSecretFailsClosed503WithoutLeakingSecretPath() {
        String missingPath = SECRET_FILE.resolveSibling("missing-workload-secret-file.txt").toString();
        properties.setS01WorkloadSecretPath(missingPath);

        var ex = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorize(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-no-secret"));

        assertEquals(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE, ex.getError());
        assertFalse(ex.getMessage().contains(missingPath));
        assertFalse(ex.getMessage().contains(WORKLOAD_SECRET));
    }

    @Test
    void invalidServiceTokenOrUnexpectedEvaluateResponseFailsClosed503() {
        SERVICE_TOKEN_BODY.set("""
                {"code":"SERVICE_TOKEN_ISSUED","message":"Service token issued","data":{
                  "accessToken":"tok","tokenType":"Bearer","expiresIn":120}}
                """);
        var badExpiry = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorize(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-bad-ttl"));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE, badExpiry.getError());

        SERVICE_TOKEN_BODY.set(null);
        EVALUATE_BODY.set("""
                {"code":"AUTHORIZATION_EVALUATED","message":"Authorization evaluated","data":{
                  "decision":"ALLOW","reasonCode":"UNEXPECTED","action":"REPOSITORY_CONNECT",
                  "tenantId":"%s","workspaceId":"%s","repositoryConnectionId":null,
                  "authzRevision":12,"evaluatedAt":"%s","decisionId":"%s"}}
                """.formatted(TENANT, WORKSPACE, Instant.now(), DECISION_ID));
        var unexpectedReason = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorize(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-bad-allow"));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE, unexpectedReason.getError());

        EVALUATE_BODY.set("""
                {"code":"AUTHORIZATION_EVALUATED","message":"Authorization evaluated","data":{
                  "decision":"ALLOW","reasonCode":null,"action":"REPOSITORY_CONNECT",
                  "tenantId":"%s","workspaceId":"%s","repositoryConnectionId":"%s",
                  "authzRevision":12,"evaluatedAt":"%s","decisionId":"%s"}}
                """.formatted(TENANT, WORKSPACE, UUID.randomUUID(), Instant.now(), DECISION_ID));
        var unexpectedRepo = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorize(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-nonnull-repo"));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE, unexpectedRepo.getError());
    }

    private static Path writeSecretFile() {
        try {
            Path file = Files.createTempFile("liv152-s02-secret-", ".txt");
            Files.writeString(file, WORKLOAD_SECRET, StandardCharsets.UTF_8);
            file.toFile().deleteOnExit();
            return file;
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static HttpServer startS01Server() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/v1/users/me/access-context", exchange -> {
                ACCESS_CONTEXT_CALLS.incrementAndGet();
                CAPTURED_ACCESS_BEARER.set(exchange.getRequestHeaders().getFirst("Authorization"));
                CAPTURED_ACCESS_CORRELATION.set(exchange.getRequestHeaders().getFirst("X-Correlation-ID"));
                int status = ACCESS_CONTEXT_STATUS.get();
                String body = ACCESS_CONTEXT_BODY.get();
                if (body == null) {
                    body = """
                            {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                              "identityId":"%s","tenantId":"%s","authzRevision":12,"evaluatedAt":"%s",
                              "tenantRoles":[],"tenantPermissions":[],"workspaceGrants":[{
                                "workspaceId":"%s","roles":["DEVELOPER"],"permissions":["WORKSPACE_VIEW","REPOSITORY_CONNECT"],
                                "repositoryIds":[]}]}}
                            """.formatted(ACTOR, TENANT, Instant.now(), WORKSPACE);
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", status == 200 ? "application/json" : "application/problem+json");
                exchange.sendResponseHeaders(status, bytes.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(bytes);
                }
            });
            server.createContext("/internal/v1/auth/service-tokens", exchange -> {
                SERVICE_TOKEN_CALLS.incrementAndGet();
                CAPTURED_TOKEN_BASIC.set(exchange.getRequestHeaders().getFirst("Authorization"));
                byte[] reqBytes = exchange.getRequestBody().readAllBytes();
                if (reqBytes.length > 0) {
                    CAPTURED_TOKEN_REQUEST.set(JSON.readTree(reqBytes));
                }
                int status = SERVICE_TOKEN_STATUS.get();
                String body = SERVICE_TOKEN_BODY.get();
                if (body == null) {
                    body = """
                            {"code":"SERVICE_TOKEN_ISSUED","message":"Service token issued","data":{
                              "accessToken":"s02-service-jwt-fixture","tokenType":"Bearer","expiresIn":45}}
                            """;
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", status == 200 ? "application/json" : "application/problem+json");
                exchange.sendResponseHeaders(status, bytes.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(bytes);
                }
            });
            server.createContext("/internal/v1/authorization/evaluate", exchange -> {
                EVALUATE_CALLS.incrementAndGet();
                CAPTURED_EVAL_USER_AUTH.set(exchange.getRequestHeaders().getFirst("Authorization"));
                CAPTURED_EVAL_SERVICE_ASSERTION.set(exchange.getRequestHeaders().getFirst("X-LD-Service-Assertion"));
                byte[] reqBytes = exchange.getRequestBody().readAllBytes();
                if (reqBytes.length > 0) {
                    CAPTURED_EVAL_REQUEST.set(JSON.readTree(reqBytes));
                }
                int status = EVALUATE_STATUS.get();
                String body = EVALUATE_BODY.get();
                if (body == null) {
                    body = """
                            {"code":"AUTHORIZATION_EVALUATED","message":"Authorization evaluated","data":{
                              "decision":"ALLOW","reasonCode":null,"action":"REPOSITORY_CONNECT",
                              "tenantId":"%s","workspaceId":"%s","repositoryConnectionId":null,
                              "authzRevision":12,"evaluatedAt":"%s","decisionId":"%s"}}
                            """.formatted(TENANT, WORKSPACE, Instant.now(), DECISION_ID);
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", status == 200 ? "application/json" : "application/problem+json");
                exchange.sendResponseHeaders(status, bytes.length);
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
