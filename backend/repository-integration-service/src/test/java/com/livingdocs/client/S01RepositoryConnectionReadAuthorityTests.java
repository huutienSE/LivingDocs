package com.livingdocs.client;

import static org.junit.jupiter.api.Assertions.*;

import com.livingdocs.RepositoryIntegrationServiceApplication;
import com.livingdocs.config.RepositoryConnectionListProperties;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.model.RepositoryConnectionAccessLevel;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.service.S01RepositoryConnectionReadAuthority;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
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
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Spec-driven Test-First suite for S01RepositoryConnectionReadAuthority (D01, D05, Q1-B1, AC-02, AC-08). */
@SpringBootTest(
        classes = RepositoryIntegrationServiceApplication.class,
        properties = {
                "spring.config.import=",
                "livingdocs.github.authorization.allow-local-http=true"
        })
@ActiveProfiles("db")
class S01RepositoryConnectionReadAuthorityTests {

    private static final UUID ACTOR = UUID.fromString("15310000-0000-4000-8000-000000000001");
    private static final UUID WORKSPACE = UUID.fromString("15310000-0000-4000-8000-000000000002");
    private static final UUID OTHER_WORKSPACE = UUID.fromString("15310000-0000-4000-8000-000000000099");
    private static final UUID TENANT = UUID.fromString("15310000-0000-4000-8000-000000000003");
    private static final UUID REPO_1 = UUID.fromString("15310000-0000-4000-8000-000000000101");
    private static final UUID REPO_2 = UUID.fromString("15310000-0000-4000-8000-000000000102");
    private static final String RAW_USER_JWT = "header.payload.rawUserJwtFixture153";

    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_liv153_s01read")
                    .withUsername("postgres").withPassword("test-only");

    private static final AtomicInteger ACCESS_CONTEXT_CALLS = new AtomicInteger();
    private static final AtomicInteger ACCESS_CONTEXT_STATUS = new AtomicInteger(200);
    private static final AtomicInteger ACCESS_CONTEXT_DELAY_MS = new AtomicInteger(0);
    private static final AtomicReference<String> ACCESS_CONTEXT_BODY = new AtomicReference<>();
    private static final AtomicReference<String> CAPTURED_BEARER = new AtomicReference<>();
    private static final AtomicReference<String> CAPTURED_CORRELATION = new AtomicReference<>();

    private static final HttpServer S01 = startS01Server();

    static {
        if (DATABASE != null) {
            DATABASE.start();
            try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), "postgres", "test-only");
                 var statement = connection.createStatement()) {
                statement.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                statement.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                statement.execute("GRANT CONNECT ON DATABASE s02_liv153_s01read TO ld_s02_migrator, ld_s02_app");
                statement.execute("CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator");
                statement.execute("GRANT USAGE ON SCHEMA repository TO ld_s02_app");
            } catch (SQLException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    @Autowired
    private S01RepositoryConnectionReadAuthority authority;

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
        String base = "http://127.0.0.1:" + S01.getAddress().getPort();
        registry.add("livingdocs.github.authorization.s01-base-uri", () -> base);
    }

    @BeforeEach
    void resetServer() {
        ACCESS_CONTEXT_CALLS.set(0);
        ACCESS_CONTEXT_STATUS.set(200);
        ACCESS_CONTEXT_DELAY_MS.set(0);
        ACCESS_CONTEXT_BODY.set(null);
        CAPTURED_BEARER.set(null);
        CAPTURED_CORRELATION.set(null);
        listProperties.setS01CallTimeout(Duration.ofMillis(1500));
        listProperties.setS01SnapshotMaxAge(Duration.ofSeconds(5));
        listProperties.setReadPermission("WORKSPACE_VIEW");
        listProperties.setAdminTenantPermission("TENANT_ADMIN");
        listProperties.setAdminWorkspacePermission("");
    }

    @AfterEach
    void restoreDefaults() {
        listProperties.setS01CallTimeout(Duration.ofMillis(1500));
        listProperties.setS01SnapshotMaxAge(Duration.ofSeconds(5));
    }

    @Test
    void adminWithTenantAdminAndWorkspaceViewReceivesAdminScope() {
        ACCESS_CONTEXT_BODY.set("""
                {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                  "identityId":"%s","tenantId":"%s","authzRevision":17,"evaluatedAt":"%s",
                  "tenantRoles":["TENANT_OWNER"],"tenantPermissions":["TENANT_ADMIN"],"workspaceGrants":[{
                    "workspaceId":"%s","roles":["TECHNICAL_LEAD"],"permissions":["WORKSPACE_VIEW"],
                    "repositoryIds":[]}]}}
                """.formatted(ACTOR, TENANT, Instant.now(), WORKSPACE));

        var authz = authority.authorizeRead(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-admin");

        assertEquals(ACTOR, authz.getActorIdentityId());
        assertEquals(TENANT, authz.getTenantId());
        assertEquals(WORKSPACE, authz.getWorkspaceId());
        assertEquals(RepositoryConnectionAccessLevel.ADMIN, authz.getAccessLevel());
        assertEquals(17L, authz.getAuthzRevision());
        assertNotNull(authz.getEvaluatedAt());
        assertEquals(1, ACCESS_CONTEXT_CALLS.get());
        assertEquals("Bearer " + RAW_USER_JWT, CAPTURED_BEARER.get());
        assertEquals("corr-admin", CAPTURED_CORRELATION.get());
    }

    @Test
    void consumerWithWorkspaceViewReceivesScopedRepositoryIds() {
        ACCESS_CONTEXT_BODY.set("""
                {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                  "identityId":"%s","tenantId":"%s","authzRevision":18,"evaluatedAt":"%s",
                  "tenantRoles":[],"tenantPermissions":[],"workspaceGrants":[{
                    "workspaceId":"%s","roles":["DEVELOPER"],"permissions":["WORKSPACE_VIEW"],
                    "repositoryIds":["%s","%s"]}]}}
                """.formatted(ACTOR, TENANT, Instant.now(), WORKSPACE, REPO_1, REPO_2));

        var authz = authority.authorizeRead(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-consumer");

        assertEquals(RepositoryConnectionAccessLevel.CONSUMER, authz.getAccessLevel());
        assertEquals(Set.of(REPO_1, REPO_2), authz.getAuthorizedRepositoryIds());
    }

    @Test
    void consumerWithEmptyRepositoryIdsReceivesEmptyScope() {
        ACCESS_CONTEXT_BODY.set("""
                {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                  "identityId":"%s","tenantId":"%s","authzRevision":19,"evaluatedAt":"%s",
                  "tenantRoles":[],"tenantPermissions":[],"workspaceGrants":[{
                    "workspaceId":"%s","roles":["DEVELOPER"],"permissions":["WORKSPACE_VIEW"],
                    "repositoryIds":[]}]}}
                """.formatted(ACTOR, TENANT, Instant.now(), WORKSPACE));

        var authz = authority.authorizeRead(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-empty");

        assertEquals(RepositoryConnectionAccessLevel.CONSUMER, authz.getAccessLevel());
        assertTrue(authz.getAuthorizedRepositoryIds().isEmpty());
    }

    @Test
    void dualPermissionActorReceivesAdminScope() {
        ACCESS_CONTEXT_BODY.set("""
                {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                  "identityId":"%s","tenantId":"%s","authzRevision":20,"evaluatedAt":"%s",
                  "tenantRoles":["TENANT_OWNER"],"tenantPermissions":["TENANT_ADMIN"],"workspaceGrants":[{
                    "workspaceId":"%s","roles":["DEVELOPER"],"permissions":["WORKSPACE_VIEW"],
                    "repositoryIds":["%s"]}]}}
                """.formatted(ACTOR, TENANT, Instant.now(), WORKSPACE, REPO_1));

        var authz = authority.authorizeRead(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-dual");

        assertEquals(RepositoryConnectionAccessLevel.ADMIN, authz.getAccessLevel());
    }

    @Test
    void repositoryConnectOnlyWithoutWorkspaceViewReturns404WorkspaceNotFound() {
        ACCESS_CONTEXT_BODY.set("""
                {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                  "identityId":"%s","tenantId":"%s","authzRevision":21,"evaluatedAt":"%s",
                  "tenantRoles":[],"tenantPermissions":[],"workspaceGrants":[{
                    "workspaceId":"%s","roles":["TECHNICAL_LEAD"],"permissions":["REPOSITORY_CONNECT"],
                    "repositoryIds":["%s"]}]}}
                """.formatted(ACTOR, TENANT, Instant.now(), WORKSPACE, REPO_1));

        var ex = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorizeRead(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-connect-only"));

        assertEquals(RepositoryConnectionError.WORKSPACE_NOT_FOUND, ex.getError());
    }

    @Test
    void roleNamesAloneWithoutAdminPermissionDoNotGrantAdmin() {
        ACCESS_CONTEXT_BODY.set("""
                {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                  "identityId":"%s","tenantId":"%s","authzRevision":22,"evaluatedAt":"%s",
                  "tenantRoles":["TENANT_OWNER"],"tenantPermissions":[],"workspaceGrants":[{
                    "workspaceId":"%s","roles":["TECHNICAL_LEAD"],"permissions":["WORKSPACE_VIEW"],
                    "repositoryIds":["%s"]}]}}
                """.formatted(ACTOR, TENANT, Instant.now(), WORKSPACE, REPO_1));

        var authz = authority.authorizeRead(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-no-heuristic");

        assertEquals(RepositoryConnectionAccessLevel.CONSUMER, authz.getAccessLevel());
        assertEquals(Set.of(REPO_1), authz.getAuthorizedRepositoryIds());
    }

    @Test
    void missingWorkspaceGrantOrNullTenantOrS01ForbiddenAllReturnIndistinguishable404() {
        ACCESS_CONTEXT_BODY.set("""
                {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                  "identityId":"%s","tenantId":null,"authzRevision":1,"evaluatedAt":"%s",
                  "tenantRoles":[],"tenantPermissions":[],"workspaceGrants":[]}}
                """.formatted(ACTOR, Instant.now()));
        var nullTenant = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorizeRead(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-404-a"));

        ACCESS_CONTEXT_BODY.set("""
                {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                  "identityId":"%s","tenantId":"%s","authzRevision":1,"evaluatedAt":"%s",
                  "tenantRoles":[],"tenantPermissions":["TENANT_ADMIN"],"workspaceGrants":[]}}
                """.formatted(ACTOR, TENANT, Instant.now()));
        var noGrant = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorizeRead(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-404-b"));

        ACCESS_CONTEXT_BODY.set("""
                {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                  "identityId":"%s","tenantId":"%s","authzRevision":1,"evaluatedAt":"%s",
                  "tenantRoles":[],"tenantPermissions":[],"workspaceGrants":[{
                    "workspaceId":"%s","roles":["DEVELOPER"],"permissions":["WORKSPACE_VIEW"],
                    "repositoryIds":["%s"]}]}}
                """.formatted(ACTOR, TENANT, Instant.now(), OTHER_WORKSPACE, REPO_1));
        var otherWorkspace = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorizeRead(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-404-c"));

        ACCESS_CONTEXT_STATUS.set(403);
        ACCESS_CONTEXT_BODY.set("{\"code\":\"AUTHZ_DENIED\"}");
        var s01Forbidden = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorizeRead(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-404-d"));

        for (var ex : Set.of(nullTenant, noGrant, otherWorkspace, s01Forbidden)) {
            assertEquals(RepositoryConnectionError.WORKSPACE_NOT_FOUND, ex.getError());
            assertEquals(404, ex.getError().getStatus());
            assertEquals(RepositoryConnectionError.WORKSPACE_NOT_FOUND.getDetail(), ex.getError().getDetail());
        }
    }

    @Test
    void s01UnauthorizedMapsTo401Unauthenticated() {
        ACCESS_CONTEXT_STATUS.set(401);
        ACCESS_CONTEXT_BODY.set("{\"code\":\"UNAUTHENTICATED\"}");

        var ex = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorizeRead(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-401"));

        assertEquals(RepositoryConnectionError.UNAUTHENTICATED, ex.getError());
    }

    @Test
    void s01UnavailableMalformedStaleOrIdentityMismatchFailsClosed503() {
        ACCESS_CONTEXT_STATUS.set(503);
        ACCESS_CONTEXT_BODY.set("{\"code\":\"INTERNAL_ERROR\"}");
        var down = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorizeRead(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-503"));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE, down.getError());

        ACCESS_CONTEXT_STATUS.set(200);
        ACCESS_CONTEXT_BODY.set("""
                {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                  "identityId":"%s","tenantId":"%s","authzRevision":1,"evaluatedAt":"%s",
                  "tenantRoles":[],"tenantPermissions":[],"workspaceGrants":[{
                    "workspaceId":"%s","roles":["DEVELOPER"],"permissions":["WORKSPACE_VIEW"],
                    "repositoryIds":[]}]}}
                """.formatted(ACTOR, TENANT, Instant.now().minusSeconds(10), WORKSPACE));
        var stale = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorizeRead(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-stale"));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE, stale.getError());

        ACCESS_CONTEXT_BODY.set("""
                {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                  "identityId":"%s","tenantId":"%s","authzRevision":1,"evaluatedAt":"%s",
                  "tenantRoles":[],"tenantPermissions":[],"workspaceGrants":[]}}
                """.formatted(UUID.randomUUID(), TENANT, Instant.now()));
        var wrongActor = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorizeRead(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-actor"));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE, wrongActor.getError());

        ACCESS_CONTEXT_BODY.set("""
                {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                  "identityId":"%s","tenantId":"%s","authzRevision":1,"evaluatedAt":"%s",
                  "tenantRoles":[],"tenantPermissions":[],"workspaceGrants":[{
                    "workspaceId":"%s","roles":["DEVELOPER"],"permissions":["WORKSPACE_VIEW"]}]}}
                """.formatted(ACTOR, TENANT, Instant.now(), WORKSPACE));
        var missingRepoIds = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorizeRead(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-malformed"));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE, missingRepoIds.getError());
    }

    @Test
    void s01SlowResponseExceedingCallTimeoutFailsClosed503() {
        listProperties.setS01CallTimeout(Duration.ofMillis(300));
        ACCESS_CONTEXT_DELAY_MS.set(1500);

        long startNanos = System.nanoTime();
        var ex = assertThrows(RepositoryConnectionException.class,
                () -> authority.authorizeRead(new GitHubAuthorizationUser(ACTOR, RAW_USER_JWT), WORKSPACE, "corr-timeout"));
        long elapsedNanos = System.nanoTime() - startNanos;

        assertEquals(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE, ex.getError());
        assertTrue(elapsedNanos < 1_200_000_000L);
    }

    private static HttpServer startS01Server() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/v1/users/me/access-context", exchange -> {
                ACCESS_CONTEXT_CALLS.incrementAndGet();
                CAPTURED_BEARER.set(exchange.getRequestHeaders().getFirst("Authorization"));
                CAPTURED_CORRELATION.set(exchange.getRequestHeaders().getFirst("X-Correlation-ID"));
                int delay = ACCESS_CONTEXT_DELAY_MS.get();
                if (delay > 0) {
                    try {
                        Thread.sleep(delay);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                int status = ACCESS_CONTEXT_STATUS.get();
                String body = ACCESS_CONTEXT_BODY.get();
                if (body == null) {
                    body = """
                            {"code":"ACCESS_CONTEXT_LOADED","message":"Access context loaded","data":{
                              "identityId":"%s","tenantId":"%s","authzRevision":1,"evaluatedAt":"%s",
                              "tenantRoles":[],"tenantPermissions":[],"workspaceGrants":[{
                                "workspaceId":"%s","roles":["DEVELOPER"],"permissions":["WORKSPACE_VIEW"],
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
            server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
            server.start();
            return server;
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
