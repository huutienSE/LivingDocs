package com.livingdocs.identity;

import com.livingdocs.identity.exception.SessionException;
import com.livingdocs.identity.service.SessionLifecycleService;
import com.livingdocs.identity.service.impl.SessionLifecycleServiceImpl;
import com.livingdocs.identity.service.RegistrationService;
import com.livingdocs.identity.repository.RefreshSessionRepository;
import com.livingdocs.identity.security.RedisSessionRateLimiter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("db")
@Testcontainers
class SessionLifecycleIntegrationTest {
    private static final String ORIGIN = "http://localhost:3000";
    private static final String PASSWORD = "A-secure-password-123";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("livingdocs").withUsername("postgres").withPassword("postgres")
            .withInitScript("s01-test-schema.sql");

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8.2-alpine").withExposedPorts(6379);

    private static final TestSecrets TEST_SECRETS = testSecrets();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("DB_URL", POSTGRES::getJdbcUrl);
        registry.add("DB_SCHEMA", () -> "identity");
        registry.add("DB_USERNAME", () -> "ld_s01_app");
        registry.add("DB_PASSWORD", () -> "test_app_password");
        registry.add("FLYWAY_USERNAME", POSTGRES::getUsername);
        registry.add("FLYWAY_PASSWORD", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", REDIS::getFirstMappedPort);
        registry.add("livingdocs.security.login.rate-limit.pepper-path", () -> TEST_SECRETS.pepper().toString());
        registry.add("livingdocs.security.jwt.private-key-path", () -> TEST_SECRETS.privateKey().toString());
        registry.add("livingdocs.security.jwt.public-key-path", () -> TEST_SECRETS.publicKey().toString());
        registry.add("livingdocs.security.session.allowed-origins", () -> ORIGIN);
    }

    @Autowired MockMvc mvc;
    @Autowired RegistrationService registration;
    @Autowired SessionLifecycleService sessions;
    @Autowired RefreshSessionRepository refreshRepository;
    @Autowired RedisSessionRateLimiter sessionRateLimiter;
    @Autowired TransactionTemplate transactionTemplate;
    @Autowired JdbcTemplate jdbc;

    @Test
    void browserLoginRotatesAndReplayRevokesFamily() throws Exception {
        String email = freshIdentity();
        MvcResult first = login(email);
        String original = cookie(first, "ld_refresh");
        String csrf = cookie(first, "ld_csrf");
        assertThat(first.getResponse().getContentAsString()).doesNotContain(original, csrf);
        assertThat(first.getResponse().getHeaders("Set-Cookie"))
                .anySatisfy(value -> assertThat(value).contains("ld_refresh=", "HttpOnly", "Secure", "SameSite=Strict", "Path=/api/v1/auth"))
                .anySatisfy(value -> assertThat(value).contains("ld_csrf=", "Secure", "SameSite=Strict", "Path=/"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity.refresh_sessions WHERE current_token_hash = ?",
                Integer.class, digest(original))).isEqualTo(1);

        MvcResult rotated = mvc.perform(post("/api/v1/auth/refresh").header("Origin", ORIGIN)
                        .header("X-CSRF-Token", csrf).header("Authorization", "Bearer expired-jwt")
                        .cookie(javaxCookie("ld_refresh", original), javaxCookie("ld_csrf", csrf)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("SESSION_REFRESHED"))
                .andExpect(jsonPath("$.data.expiresIn").value(900))
                .andReturn();
        String replacement = cookie(rotated, "ld_refresh");
        assertThat(replacement).isNotEqualTo(original);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity.refresh_token_history WHERE token_hash = ?",
                Integer.class, digest(original))).isEqualTo(1);

        String wrongCsrf = "A".repeat(43);
        mvc.perform(post("/api/v1/auth/refresh").header("Origin", ORIGIN)
                        .header("X-CSRF-Token", wrongCsrf)
                        .cookie(javaxCookie("ld_refresh", original), javaxCookie("ld_csrf", wrongCsrf)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("SESSION_CSRF_INVALID"));
        assertThat(jdbc.queryForObject("SELECT revoked_at IS NULL FROM identity.refresh_sessions WHERE current_token_hash = ?",
                Boolean.class, digest(replacement))).isTrue();

        mvc.perform(post("/api/v1/auth/refresh").header("Origin", ORIGIN).header("X-CSRF-Token", csrf)
                        .cookie(javaxCookie("ld_refresh", original), javaxCookie("ld_csrf", csrf)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("SESSION_REPLAYED"));
        assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM identity.refresh_sessions WHERE current_token_hash = ?",
                Boolean.class, digest(replacement))).isTrue();
        mvc.perform(post("/api/v1/auth/refresh").header("Origin", ORIGIN).header("X-CSRF-Token", csrf)
                        .cookie(javaxCookie("ld_refresh", replacement), javaxCookie("ld_csrf", csrf)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("SESSION_INVALID"));
    }

    @Test
    void logoutNeedsCsrfAndOriginButNotAccessJwtAndOnlyRevokesOneSession() throws Exception {
        String email = freshIdentity();
        MvcResult first = login(email);
        MvcResult second = login(email);
        String token = cookie(first, "ld_refresh");
        String csrf = cookie(first, "ld_csrf");
        mvc.perform(post("/api/v1/auth/logout").header("Origin", "https://evil.example")
                        .header("X-CSRF-Token", csrf)
                        .cookie(javaxCookie("ld_refresh", token), javaxCookie("ld_csrf", csrf)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("SESSION_ORIGIN_DENIED"));
        mvc.perform(post("/api/v1/auth/logout").header("Origin", ORIGIN)
                        .header("X-CSRF-Token", "wrong")
                        .cookie(javaxCookie("ld_refresh", token), javaxCookie("ld_csrf", csrf)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("SESSION_CSRF_INVALID"));
        mvc.perform(post("/api/v1/auth/logout").header("Origin", ORIGIN)
                        .header("X-CSRF-Token", csrf).header("Authorization", "Bearer expired-jwt")
                        .cookie(javaxCookie("ld_refresh", token), javaxCookie("ld_csrf", csrf)))
                .andExpect(status().isNoContent()).andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(post("/api/v1/auth/logout").header("Origin", ORIGIN)
                        .header("X-CSRF-Token", csrf)
                        .cookie(javaxCookie("ld_refresh", token), javaxCookie("ld_csrf", csrf)))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/v1/auth/refresh").header("Origin", ORIGIN)
                        .header("X-CSRF-Token", cookie(second, "ld_csrf"))
                        .cookie(javaxCookie("ld_refresh", cookie(second, "ld_refresh")),
                                javaxCookie("ld_csrf", cookie(second, "ld_csrf"))))
                .andExpect(status().isOk());
    }

    @Test
    void inactiveIdentityCannotRefresh() throws Exception {
        String email = freshIdentity();
        MvcResult first = login(email);
        new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())).update("UPDATE identity.identities SET status='INACTIVE' WHERE email=?", email);
        mvc.perform(post("/api/v1/auth/refresh").header("Origin", ORIGIN)
                        .header("X-CSRF-Token", cookie(first, "ld_csrf"))
                        .cookie(javaxCookie("ld_refresh", cookie(first, "ld_refresh")),
                                javaxCookie("ld_csrf", cookie(first, "ld_csrf"))))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("SESSION_INVALID"));
    }

    @Test
    void twoConcurrentRefreshesAdmitOneRotationAndRevokeOnReplay() throws Exception {
        MvcResult first = login(freshIdentity());
        String token = cookie(first, "ld_refresh");
        String csrf = cookie(first, "ld_csrf");
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> {
                start.await();
                return sessions.refresh(token, csrf);
            });
            var two = pool.submit(() -> {
                start.await();
                return sessions.refresh(token, csrf);
            });
            start.countDown();
            int success = 0;
            int replay = 0;
            for (var result : new java.util.concurrent.Future[]{one, two}) {
                try {
                    assertThat(result.get()).isNotNull();
                    success++;
                } catch (ExecutionException ex) {
                    assertThat(ex.getCause()).isInstanceOf(SessionException.class);
                    assertThat(((SessionException) ex.getCause()).getCode()).isEqualTo("SESSION_REPLAYED");
                    replay++;
                }
            }
            assertThat(success).isEqualTo(1);
            assertThat(replay).isEqualTo(1);
        }
        assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM identity.refresh_sessions WHERE csrf_hash = ?",
                Boolean.class, digest(csrf))).isTrue();
    }

    @Test
    void idleExpiryAndMissingOrHostileOriginFailClosed() throws Exception {
        MvcResult first = login(freshIdentity());
        String token = cookie(first, "ld_refresh");
        String csrf = cookie(first, "ld_csrf");
        mvc.perform(post("/api/v1/auth/refresh").header("X-CSRF-Token", csrf)
                        .cookie(javaxCookie("ld_refresh", token), javaxCookie("ld_csrf", csrf)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("SESSION_ORIGIN_DENIED"));
        mvc.perform(post("/api/v1/auth/refresh").header("Origin", "null").header("X-CSRF-Token", csrf)
                        .cookie(javaxCookie("ld_refresh", token), javaxCookie("ld_csrf", csrf)))
                .andExpect(status().isForbidden());
        jdbc.update("UPDATE identity.refresh_sessions SET idle_expires_at = now() - interval '1 second' WHERE current_token_hash = ?",
                digest(token));
        mvc.perform(post("/api/v1/auth/refresh").header("Origin", ORIGIN).header("X-CSRF-Token", csrf)
                        .cookie(javaxCookie("ld_refresh", token), javaxCookie("ld_csrf", csrf)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("SESSION_INVALID"));
    }

    @Test
    void sessionSurvivesServiceRecreationAndAbsoluteExpiryIsEnforced() throws Exception {
        MvcResult first = login(freshIdentity());
        String token = cookie(first, "ld_refresh");
        String csrf = cookie(first, "ld_csrf");
        var recreated = new SessionLifecycleServiceImpl(refreshRepository, sessionRateLimiter, transactionTemplate);
        String rotated = recreated.refresh(token, csrf).refreshToken();
        assertThat(rotated).isNotEqualTo(token);

        jdbc.update("""
                UPDATE identity.refresh_sessions
                SET created_at = now() - interval '8 days',
                    absolute_expires_at = now() - interval '1 second',
                    idle_expires_at = now() - interval '1 second'
                WHERE current_token_hash = ?
                """, digest(rotated));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> recreated.refresh(rotated, csrf))
                .isInstanceOf(SessionException.class)
                .satisfies(error -> assertThat(((SessionException) error).getCode()).isEqualTo("SESSION_INVALID"));
    }

    @Test
    void rejectedBrowserOriginDoesNotCreateSession() throws Exception {
        String email = freshIdentity();
        int before = jdbc.queryForObject("SELECT count(*) FROM identity.refresh_sessions", Integer.class);
        for (String rejected : new String[]{"null", "https://evil.example"}) {
            mvc.perform(post("/api/v1/auth/login").header("Origin", rejected)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("SESSION_ORIGIN_DENIED"));
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity.refresh_sessions", Integer.class)).isEqualTo(before);
    }

    @Test
    void refreshRateLimitDoesNotPreventValidLogout() throws Exception {
        MvcResult first = login(freshIdentity());
        String token = cookie(first, "ld_refresh");
        String csrf = cookie(first, "ld_csrf");
        String validShapeWrongCsrf = "A".repeat(43);
        for (int attempt = 0; attempt < 10; attempt++) {
            mvc.perform(post("/api/v1/auth/refresh").header("Origin", ORIGIN)
                            .header("X-CSRF-Token", validShapeWrongCsrf)
                            .cookie(javaxCookie("ld_refresh", token), javaxCookie("ld_csrf", validShapeWrongCsrf)))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(post("/api/v1/auth/refresh").header("Origin", ORIGIN)
                        .header("X-CSRF-Token", csrf)
                        .cookie(javaxCookie("ld_refresh", token), javaxCookie("ld_csrf", csrf)))
                .andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("SESSION_RATE_LIMITED"));
        mvc.perform(post("/api/v1/auth/logout").header("Origin", ORIGIN)
                        .header("X-CSRF-Token", csrf)
                        .cookie(javaxCookie("ld_refresh", token), javaxCookie("ld_csrf", csrf)))
                .andExpect(status().isNoContent());
    }

    @Test
    void familyRateLimitPersistsAcrossSuccessfulTokenRotations() throws Exception {
        MvcResult first = login(freshIdentity());
        String token = cookie(first, "ld_refresh");
        String csrf = cookie(first, "ld_csrf");
        for (int attempt = 0; attempt < 10; attempt++) {
            token = sessions.refresh(token, csrf).refreshToken();
        }
        String current = token;
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> sessions.refresh(current, csrf))
                .isInstanceOf(SessionException.class)
                .satisfies(ex -> assertThat(((SessionException) ex).getCode()).isEqualTo("SESSION_RATE_LIMITED"));
        sessions.logout(current, csrf);
    }

    @Test
    void runtimeOpenApiPublishesCookieAndCsrfContract() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components.securitySchemes.refreshCookie.in").value("cookie"))
                .andExpect(jsonPath("$.components.securitySchemes.refreshCookie.name").value("ld_refresh"))
                .andExpect(jsonPath("$.paths['/api/v1/auth/login'].post.requestBody.content['application/json'].example.email").value("person@example.com"))
                .andExpect(jsonPath("$.paths['/api/v1/auth/login'].post.responses['200'].content['application/json'].example.code").value("LOGIN_SUCCEEDED"))
                .andExpect(jsonPath("$.paths['/api/v1/auth/login'].post.responses['401'].content['application/problem+json'].example.code").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.paths['/api/v1/auth/refresh'].post.operationId").value("api004_post"))
                .andExpect(jsonPath("$.paths['/api/v1/auth/refresh'].post.responses['200']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/auth/refresh'].post.responses['200'].content['application/json'].example.code").value("SESSION_REFRESHED"))
                .andExpect(jsonPath("$.paths['/api/v1/auth/refresh'].post.responses['401'].content['application/problem+json'].examples.replay.value.code").value("SESSION_REPLAYED"))
                .andExpect(jsonPath("$.paths['/api/v1/auth/logout'].post.operationId").value("api003_post"))
                .andExpect(jsonPath("$.paths['/api/v1/auth/logout'].post.responses['204']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/auth/logout'].post.responses['204'].content").doesNotExist());
    }

    private String freshIdentity() {
        String email = "session-" + UUID.randomUUID() + "@example.test";
        registration.registerLocal(email, PASSWORD);
        return email;
    }

    private MvcResult login(String email) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .header("Origin", ORIGIN)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn();
    }

    private static String cookie(MvcResult result, String name) {
        return result.getResponse().getHeaders("Set-Cookie").stream()
                .filter(value -> value.startsWith(name + "="))
                .map(value -> value.substring(name.length() + 1).split(";", 2)[0])
                .findFirst().orElseThrow();
    }

    private static jakarta.servlet.http.Cookie javaxCookie(String name, String value) {
        return new jakarta.servlet.http.Cookie(name, value);
    }

    private static String digest(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.US_ASCII)));
    }

    private static TestSecrets testSecrets() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            var pair = generator.generateKeyPair();
            Path privateKey = pem("PRIVATE KEY", pair.getPrivate().getEncoded());
            Path publicKey = pem("PUBLIC KEY", pair.getPublic().getEncoded());
            Path pepper = Files.createTempFile("liv187-session-pepper-", ".bin");
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            Files.write(pepper, bytes);
            pepper.toFile().deleteOnExit();
            return new TestSecrets(privateKey, publicKey, pepper);
        } catch (Exception ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    private static Path pem(String kind, byte[] bytes) throws Exception {
        Path path = Files.createTempFile("liv187-session-jwt-", ".pem");
        Files.writeString(path, "-----BEGIN " + kind + "-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(bytes)
                + "\n-----END " + kind + "-----\n", StandardCharsets.US_ASCII);
        path.toFile().deleteOnExit();
        return path;
    }

    private record TestSecrets(Path privateKey, Path publicKey, Path pepper) {}
}
