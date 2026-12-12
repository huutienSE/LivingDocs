package com.livingdocs.http;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.livingdocs.RepositoryIntegrationServiceApplication;
import com.livingdocs.client.GitHubInstallationTokenProvider;
import com.livingdocs.client.GitHubInstallationTokenProvider.RepositoryAccess;
import com.livingdocs.client.GitHubSourceClient;
import com.livingdocs.client.GitHubSourceClient.CommitDetail;
import com.livingdocs.client.GitHubSourceClient.CommitListPage;
import com.livingdocs.client.GitHubSourceClient.CommitSummary;
import com.livingdocs.client.GitHubSourceClient.DiffFile;
import com.livingdocs.client.GitHubSourceClient.PullRequestDetail;
import com.livingdocs.client.GitHubSourceClient.PullRequestListPage;
import com.livingdocs.client.GitHubSourceClient.PullRequestSummary;
import com.livingdocs.client.S01AccessContextClient;
import com.livingdocs.exception.GitHubAuthorizationException;
import com.livingdocs.exception.SourceApiException;
import com.livingdocs.exception.SourceApiException.UnavailableReason;
import com.livingdocs.model.GitHubAuthorizationError;
import com.livingdocs.model.S01AccessSnapshot;
import com.livingdocs.model.S01AccessSnapshot.WorkspaceGrant;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** End-to-end HTTP filter, JWT, S01 read-scoping, and controller contract tests for API-053/054/055. */
@SpringBootTest(
        classes = RepositoryIntegrationServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.config.import=",
                "livingdocs.github.authorization.allow-local-http=true"
        })
@ActiveProfiles("db")
@AutoConfigureMockMvc
class RepositorySourceBrowserHttpTests {

    private static final UUID ACTOR = UUID.fromString("15500000-0000-4000-8000-000000000001");
    private static final UUID TENANT = UUID.fromString("15500000-0000-4000-8000-000000000010");
    private static final UUID WORKSPACE = UUID.fromString("15500000-0000-4000-8000-000000000020");
    private static final UUID REPOSITORY = UUID.fromString("15500000-0000-4000-8000-000000000030");
    private static final UUID GITHUB_CONN = UUID.fromString("15500000-0000-4000-8000-000000000040");
    private static final String HEAD_SHA = "a".repeat(40);
    private static final String BASE_SHA = "b".repeat(40);
    private static final String BLOB_SHA = "c".repeat(40);

    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_browser_http")
                    .withUsername("postgres").withPassword("test-only");
    private static final RSAKey KEY = generateKey();
    private static final HttpServer JWKS = startJwksServer();

    static {
        if (DATABASE != null) {
            DATABASE.start();
            try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), "postgres", "test-only");
                 var statement = connection.createStatement()) {
                statement.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                statement.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                statement.execute("GRANT CONNECT ON DATABASE s02_browser_http TO ld_s02_migrator, ld_s02_app");
                statement.execute("CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator");
                statement.execute("GRANT USAGE ON SCHEMA repository TO ld_s02_app");
            } catch (SQLException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    @Autowired private MockMvc mvc;
    @MockitoBean private S01AccessContextClient accessContextClient;
    @MockitoBean private GitHubInstallationTokenProvider tokens;
    @MockitoBean private GitHubSourceClient github;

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
        registry.add("livingdocs.github.authorization.jwk-set-uri",
                () -> "http://127.0.0.1:" + JWKS.getAddress().getPort() + "/.well-known/jwks.json");
    }

    @BeforeAll
    static void seedRepository(@Autowired DataSource dataSource) throws Exception {
        try (var conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try (var scope = conn.prepareStatement("select set_config('app.tenant_id', ?, true)")) {
                scope.setString(1, TENANT.toString());
                scope.execute();
            }
            try (var insertGh = conn.prepareStatement(
                    "insert into repository.github_connections(github_connection_id,tenant_id,external_installation_ref,credential_ref,status) values (?,?,'42','fixture.pem','CONNECTED')")) {
                insertGh.setObject(1, GITHUB_CONN);
                insertGh.setObject(2, TENANT);
                insertGh.executeUpdate();
            }
            try (var insertRepo = conn.prepareStatement(
                    "insert into repository.repository_connections(repository_connection_id,tenant_id,workspace_id,github_connection_id,external_repo_id,repository_full_name,default_branch,status) values (?,?,?,?,'101','acme/payments-api','main','ACTIVE')")) {
                insertRepo.setObject(1, REPOSITORY);
                insertRepo.setObject(2, TENANT);
                insertRepo.setObject(3, WORKSPACE);
                insertRepo.setObject(4, GITHUB_CONN);
                insertRepo.executeUpdate();
            }
            conn.commit();
        }
    }

    @AfterAll
    static void cleanup() {
        JWKS.stop(0);
        if (DATABASE != null) {
            DATABASE.stop();
        }
    }

    @BeforeEach
    void setupDefaults() {
        when(accessContextClient.read(any(), any(), any(), any())).thenReturn(new S01AccessSnapshot(
                TENANT, Set.of(), 1L, Instant.now(),
                Map.of(WORKSPACE, new WorkspaceGrant(Set.of("DEVELOPER"), Set.of("WORKSPACE_VIEW"), Set.of(REPOSITORY)))));
        var ghAccess = mock(RepositoryAccess.class);
        when(tokens.openRepository(any(), anyString(), anyString(), anyString(), anyString())).thenReturn(ghAccess);
    }

    @Test
    void listsPullRequestsReadsDetailWithFilesAndInspectsCommits() throws Exception {
        when(github.listPullRequests(any(), eq("open"), eq(0), eq(20))).thenReturn(new PullRequestListPage(
                List.of(new PullRequestSummary(42, "Refund v2", "OPEN", "refs/heads/feat/refund",
                        HEAD_SHA, "refs/heads/main", BASE_SHA, "alice", Instant.parse("2026-12-11T10:00:00Z"), false)),
                false));
        when(github.readPullRequestDetail(any(), eq(42), eq(true))).thenReturn(Optional.of(new PullRequestDetail(
                42, "Refund v2", "OPEN", "refs/heads/feat/refund", HEAD_SHA, "refs/heads/main", BASE_SHA,
                "alice", Instant.parse("2026-12-11T10:00:00Z"), false, 10, 2, 1, false,
                List.of(new DiffFile("src/Refund.java", null, "modified", 10, 2, BLOB_SHA, "@@ -1 +1 @@\n+x", false)))));
        when(github.listCommits(any(), eq("refs/heads/main"), eq(0), eq(20))).thenReturn(new CommitListPage(
                List.of(new CommitSummary(HEAD_SHA, HEAD_SHA.substring(0, 7), "feat: refund header",
                        "Alice", "alice", Instant.parse("2026-12-11T09:00:00Z"), List.of(BASE_SHA))),
                false));
        when(github.readCommitDetail(any(), eq(HEAD_SHA), eq(true))).thenReturn(Optional.of(new CommitDetail(
                HEAD_SHA, HEAD_SHA.substring(0, 7), "feat: refund header", "Alice", "alice",
                Instant.parse("2026-12-11T09:00:00Z"), List.of(BASE_SHA), 4, 1, 1, false,
                List.of(new DiffFile("src/Refund.java", null, "modified", 4, 1, BLOB_SHA, "@@ -1 +1 @@\n+y", false)))));

        String bearer = "Bearer " + validUserJwt();

        mvc.perform(get("/api/v1/repositories/" + REPOSITORY + "/pull-requests")
                        .header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("PULL_REQUESTS_LISTED"))
                .andExpect(jsonPath("$.data.items[0].number").value(42))
                .andExpect(jsonPath("$.data.items[0].headSha").value(HEAD_SHA));

        mvc.perform(get("/api/v1/repositories/" + REPOSITORY + "/pull-requests/42")
                        .header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("PULL_REQUEST_READ"))
                .andExpect(jsonPath("$.data.files[0].path").value("src/Refund.java"))
                .andExpect(jsonPath("$.data.files[0].blobSha").value(BLOB_SHA));

        mvc.perform(get("/api/v1/repositories/" + REPOSITORY + "/commits")
                        .header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("COMMITS_LISTED"))
                .andExpect(jsonPath("$.data.ref").value("refs/heads/main"))
                .andExpect(jsonPath("$.data.items[0].sha").value(HEAD_SHA));

        mvc.perform(get("/api/v1/repositories/" + REPOSITORY + "/commits")
                        .queryParam("sha", HEAD_SHA)
                        .queryParam("includeFiles", "true")
                        .header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("COMMIT_READ"))
                .andExpect(jsonPath("$.data.sha").value(HEAD_SHA))
                .andExpect(jsonPath("$.data.files[0].path").value("src/Refund.java"));
    }

    @Test
    void enforcesAuthScopeFramingAndFailureMapping() throws Exception {
        String bearer = "Bearer " + validUserJwt();

        mvc.perform(get("/api/v1/repositories/" + REPOSITORY + "/pull-requests"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        mvc.perform(post("/api/v1/repositories/" + REPOSITORY + "/pull-requests")
                        .header("Authorization", bearer))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "GET"))
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));

        mvc.perform(get("/api/v1/repositories/" + REPOSITORY + "/commits")
                        .queryParam("unknown", "1")
                        .header("Authorization", bearer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        mvc.perform(get("/api/v1/repositories/" + REPOSITORY + "/pull-requests/abc")
                        .header("Authorization", bearer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        // Developer without repo grant receives indistinguishable 404 REPOSITORY_NOT_FOUND
        when(accessContextClient.read(any(), any(), any(), any())).thenReturn(new S01AccessSnapshot(
                TENANT, Set.of(), 1L, Instant.now(),
                Map.of(WORKSPACE, new WorkspaceGrant(Set.of("DEVELOPER"), Set.of("WORKSPACE_VIEW"), Set.of()))));
        mvc.perform(get("/api/v1/repositories/" + REPOSITORY + "/pull-requests")
                        .header("Authorization", bearer))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("REPOSITORY_NOT_FOUND"));
        verifyNoInteractions(github);

        // Missing commit -> 404 COMMIT_NOT_FOUND; S01 fault -> 503 AUTHORIZATION_SERVICE_UNAVAILABLE; GitHub fault -> 503
        setupDefaults();
        when(github.readCommitDetail(any(), eq(BASE_SHA), anyBoolean())).thenReturn(Optional.empty());
        mvc.perform(get("/api/v1/repositories/" + REPOSITORY + "/commits")
                        .queryParam("sha", BASE_SHA)
                        .header("Authorization", bearer))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("COMMIT_NOT_FOUND"));

        when(github.listPullRequests(any(), anyString(), anyInt(), anyInt()))
                .thenThrow(SourceApiException.unavailable(UnavailableReason.GITHUB_SOURCE_UNVERIFIED));
        mvc.perform(get("/api/v1/repositories/" + REPOSITORY + "/pull-requests")
                        .header("Authorization", bearer))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("GITHUB_VERIFICATION_UNAVAILABLE"));

        when(accessContextClient.read(any(), any(), any(), any()))
                .thenThrow(new GitHubAuthorizationException(GitHubAuthorizationError.AUTHORIZATION_CONTEXT_UNAVAILABLE));
        mvc.perform(get("/api/v1/repositories/" + REPOSITORY + "/commits")
                        .header("Authorization", bearer))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AUTHORIZATION_SERVICE_UNAVAILABLE"));
    }

    private static String validUserJwt() throws Exception {
        Instant now = Instant.now();
        var claims = new JWTClaimsSet.Builder()
                .issuer("urn:livingdocs:s01")
                .audience("livingdocs-api")
                .subject(ACTOR.toString())
                .issueTime(Date.from(now))
                .notBeforeTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300)))
                .build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(KEY));
        return jwt.serialize();
    }

    private static RSAKey generateKey() {
        try {
            var gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            var kp = gen.generateKeyPair();
            return new RSAKey.Builder((RSAPublicKey) kp.getPublic())
                    .privateKey(kp.getPrivate())
                    .keyID("s02-browser-test-key")
                    .build();
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static HttpServer startJwksServer() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            byte[] body = new JWKSet(KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            server.createContext("/.well-known/jwks.json", exchange -> {
                try (exchange) {
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            server.start();
            return server;
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }
}
