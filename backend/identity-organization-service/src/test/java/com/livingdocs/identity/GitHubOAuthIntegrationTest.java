package com.livingdocs.identity;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.livingdocs.identity.config.OAuthProperties;
import com.livingdocs.identity.service.RegistrationService;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.security.oauth2.client.endpoint.*;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.*;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Real Spring filters, PostgreSQL/Redis and production GitHub mapper; provider transport is a
 * fixture.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"db", "oauth-github"})
@Import(GitHubOAuthIntegrationTest.ProviderFixture.class)
@Testcontainers
class GitHubOAuthIntegrationTest {
    private static final String ORIGIN = "https://localhost:3000";
    private static final AtomicLong IDS = new AtomicLong(1400000);
    private static final Path KEYS = keys();

    @Container
    static final PostgreSQLContainer<?> DB =
            new PostgreSQLContainer<>("postgres:17")
                    .withDatabaseName("livingdocs")
                    .withUsername("postgres")
                    .withPassword("postgres")
                    .withInitScript("s01-test-schema.sql");

    @Container
    static final GenericContainer<?> REDIS =
            new GenericContainer<>("redis:8.2-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry p) {
        p.add("DB_URL", DB::getJdbcUrl);
        p.add("DB_SCHEMA", () -> "identity");
        p.add("DB_USERNAME", () -> "ld_s01_app");
        p.add("DB_PASSWORD", () -> "test_app_password");
        p.add("FLYWAY_USERNAME", DB::getUsername);
        p.add("FLYWAY_PASSWORD", DB::getPassword);
        p.add("spring.data.redis.host", REDIS::getHost);
        p.add("spring.data.redis.port", REDIS::getFirstMappedPort);
        p.add("S01_GITHUB_CLIENT_ID", () -> "test-only-client");
        p.add("S01_GITHUB_CLIENT_SECRET", () -> "test-only-secret");
        p.add("S01_OAUTH_ORIGIN", () -> ORIGIN);
        p.add("livingdocs.security.oauth.enabled", () -> "true");
        p.add("livingdocs.security.oauth.origin", () -> ORIGIN);
        p.add("livingdocs.security.oauth.completion-uri", () -> ORIGIN + "/auth/oauth/complete");
        p.add("livingdocs.security.oauth.key-path", () -> KEYS.resolve("context.key").toString());
        p.add("livingdocs.security.session.allowed-origins", () -> ORIGIN);
        p.add("livingdocs.security.session.cookie-secure", () -> "true");
        p.add(
                "livingdocs.security.jwt.private-key-path",
                () -> KEYS.resolve("private.pem").toString());
        p.add(
                "livingdocs.security.jwt.public-key-path",
                () -> KEYS.resolve("public.pem").toString());
        p.add(
                "livingdocs.security.login.rate-limit.pepper-path",
                () -> KEYS.resolve("context.key").toString());
    }

    static class Fixture {
        long id;
        boolean verified;
        int profileStatus;
        int emailsStatus;
        int calls;
        Set<String> scopes;
        String login;

        String email() {
            return "github-" + id + "@example.org";
        }
    }

    @TestConfiguration
    static class ProviderFixture {
        @Bean
        Fixture fixture() {
            return new Fixture();
        }

        @Bean
        @Primary
        RestClient.Builder fixtureHttp(Fixture f) {
            return RestClient.builder()
                    .requestInterceptor(
                            (request, body, chain) -> {
                                f.calls++;
                                assertThat(request.getURI().getHost()).isEqualTo("api.github.com");
                                assertThat(request.getHeaders().getFirst("Authorization"))
                                        .isEqualTo("Bearer test-only-token");
                                assertThat(request.getHeaders().getFirst("X-GitHub-Api-Version"))
                                        .isEqualTo("2026-03-10");
                                boolean profile = request.getURI().getPath().equals("/user");
                                int status = profile ? f.profileStatus : f.emailsStatus;
                                String json =
                                        profile
                                                ? "{\"id\":"
                                                        + f.id
                                                        + ",\"login\":\""
                                                        + f.login
                                                        + "\",\"email\":null}"
                                                : "[{\"email\":\""
                                                        + f.email()
                                                        + "\",\"primary\":true,\"verified\":"
                                                        + f.verified
                                                        + "}]";
                                if (status != 200)
                                    json = "{\"sensitive-provider-detail\":\"test-only-token\"}";
                                var response =
                                        new MockClientHttpResponse(
                                                json.getBytes(StandardCharsets.UTF_8),
                                                HttpStatus.valueOf(status));
                                response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
                                return response;
                            });
        }

        @Bean
        OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> tokenFixture(
                Fixture f) {
            return grant -> {
                var exchange = grant.getAuthorizationExchange();
                var request = exchange.getAuthorizationRequest();
                String verifier = request.getAttribute("code_verifier");
                try {
                    String challenge =
                            Base64.getUrlEncoder()
                                    .withoutPadding()
                                    .encodeToString(
                                            MessageDigest.getInstance("SHA-256")
                                                    .digest(
                                                            verifier.getBytes(
                                                                    StandardCharsets.US_ASCII)));
                    if (!challenge.equals(request.getAdditionalParameters().get("code_challenge"))
                            || "reject".equals(exchange.getAuthorizationResponse().getCode()))
                        throw new IllegalArgumentException();
                } catch (Exception invalid) {
                    throw new OAuth2AuthenticationException(new OAuth2Error("invalid_grant"));
                }
                return OAuth2AccessTokenResponse.withToken("test-only-token")
                        .tokenType(OAuth2AccessToken.TokenType.BEARER)
                        .expiresIn(60)
                        .scopes(f.scopes)
                        .build();
            };
        }
    }

    @Autowired MockMvc mvc;
    @Autowired Fixture fixture;
    @Autowired JdbcTemplate jdbc;
    @Autowired RegistrationService registration;
    @Autowired ClientRegistrationRepository registrations;
    @Autowired OAuthProperties oauthProperties;
    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void reset() {
        fixture.id = IDS.incrementAndGet();
        fixture.verified = true;
        fixture.profileStatus = 200;
        fixture.emailsStatus = 200;
        fixture.calls = 0;
        fixture.scopes = Set.of("read:user", "user:email");
        fixture.login = "original-name";
    }

    record Attempt(Cookie browser, Cookie csrf, String state, String authorizationUrl) {}

    private Attempt start() throws Exception {
        var result =
                mvc.perform(get("/api/v1/auth/github/start").secure(true).header("Origin", ORIGIN))
                        .andExpect(status().isOk())
                        .andReturn();
        String url =
                json.readTree(result.getResponse().getContentAsString())
                        .path("data")
                        .path("authorizationUrl")
                        .asText();
        var query = new HashMap<String, String>();
        for (String part : java.net.URI.create(url).getRawQuery().split("&")) {
            var entry = part.split("=", 2);
            query.put(entry[0], URLDecoder.decode(entry[1], StandardCharsets.UTF_8));
        }
        assertThat(query.get("code_challenge_method")).isEqualTo("S256");
        assertThat(query.get("redirect_uri")).isEqualTo(ORIGIN + "/api/v1/auth/github/callback");
        assertThat(result.getResponse().getHeaders("Set-Cookie"))
                .anySatisfy(
                        cookie -> {
                            assertThat(cookie)
                                    .contains(
                                            "__Secure-ld-oauth=",
                                            "Secure",
                                            "HttpOnly",
                                            "SameSite=Lax");
                        });
        return new Attempt(
                cookie(result, "__Secure-ld-oauth"),
                cookie(result, "ld_oauth_csrf"),
                query.get("state"),
                url);
    }

    private static Cookie cookie(MvcResult result, String name) {
        String value =
                result.getResponse().getHeaders("Set-Cookie").stream()
                        .filter(h -> h.startsWith(name + "="))
                        .findFirst()
                        .orElseThrow()
                        .split(";", 2)[0]
                        .substring(name.length() + 1);
        return new Cookie(name, value);
    }

    private void callback(Attempt a, String code) throws Exception {
        mvc.perform(
                        get("/api/v1/auth/github/callback")
                                .secure(true)
                                .param("state", a.state())
                                .param("code", code)
                                .param("iss", "https://github.com/login/oauth")
                                .cookie(a.browser()))
                .andExpect(status().isSeeOther())
                .andExpect(header().string("Location", ORIGIN + "/auth/oauth/complete"))
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    private ResultActions complete(Attempt a) throws Exception {
        return mvc.perform(
                post("/api/v1/auth/oauth/complete")
                        .secure(true)
                        .header("Origin", ORIGIN)
                        .header("X-OAuth-CSRF", a.csrf().getValue())
                        .cookie(a.browser(), a.csrf()));
    }

    private long identities() {
        return jdbc.queryForObject("select count(*) from identity.identities", Long.class);
    }

    @Test
    void createsOAuthOnlyIdentityAndIssuesUsableJwtWithoutAutomaticRoles() throws Exception {
        var a = start();
        callback(a, "good");
        var done =
                complete(a)
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.code").value("LOGIN_SUCCEEDED"))
                        .andExpect(header().string("Cache-Control", "no-store"))
                        .andReturn();
        String token =
                json.readTree(done.getResponse().getContentAsString())
                        .path("data")
                        .path("accessToken")
                        .asText();
        mvc.perform(
                        get("/api/v1/users/me/access-context")
                                .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tenantId").isEmpty())
                .andExpect(jsonPath("$.data.tenantRoles").isEmpty());
        assertThat(
                        jdbc.queryForObject(
                                "select password_hash is null from identity.identities where"
                                    + " email=?",
                                Boolean.class,
                                fixture.email()))
                .isTrue();
        assertThat(
                        jdbc.queryForObject(
                                "select subject from identity.external_identities where subject=?",
                                String.class,
                                Long.toString(fixture.id)))
                .isEqualTo(Long.toString(fixture.id));
        assertThat(
                        jdbc.queryForObject(
                                "select payload from identity.oauth_contexts where id=?",
                                String.class,
                                UUID.fromString(a.browser().getValue().split("\\.")[0])))
                .doesNotContain("test-only-token", token);
        complete(a).andExpect(status().isBadRequest());
    }

    @Test
    void reloginWithRenamedGitHubUserAndUnverifiedCurrentEmailKeepsIdentity() throws Exception {
        var first = start();
        callback(first, "good");
        complete(first).andExpect(status().isOk());
        long count = identities();
        fixture.login = "changed-name";
        fixture.verified = false;
        var second = start();
        callback(second, "good");
        complete(second).andExpect(status().isOk());
        assertThat(identities()).isEqualTo(count);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from identity.external_identities where subject=?",
                                Long.class,
                                Long.toString(fixture.id)))
                .isEqualTo(1);
    }

    @Test
    void emailCollisionNeverLinksOrCreatesAnotherIdentity() throws Exception {
        registration.registerLocal(fixture.email(), "A-secure-password-123");
        long before = identities();
        var a = start();
        callback(a, "good");
        complete(a)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OAUTH_ACCOUNT_CONFLICT"));
        assertThat(identities()).isEqualTo(before);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from identity.external_identities where subject=?",
                                Long.class,
                                Long.toString(fixture.id)))
                .isZero();
    }

    @Test
    void unverifiedPrimaryCannotCreateAnIdentity() throws Exception {
        fixture.verified = false;
        long before = identities();
        var a = start();
        callback(a, "good");
        complete(a)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("OAUTH_EMAIL_UNVERIFIED"));
        assertThat(identities()).isEqualTo(before);
    }

    @Test
    void deniedConsentReturnsSafeOneTimeCompletionError() throws Exception {
        var a = start();
        long before = identities();
        mvc.perform(
                        get("/api/v1/auth/github/callback")
                                .secure(true)
                                .param("state", a.state())
                                .param("error", "access_denied")
                                .param("iss", "https://github.com/login/oauth")
                                .cookie(a.browser()))
                .andExpect(status().isSeeOther())
                .andExpect(header().string("Location", ORIGIN + "/auth/oauth/complete"));
        complete(a)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("OAUTH_CONSENT_DENIED"));
        complete(a)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("OAUTH_REQUEST_INVALID"));
        assertThat(identities()).isEqualTo(before);
        assertThat(fixture.calls).isZero();
    }

    @Test
    void providerOutageFailsClosedAndDoesNotReturnUpstreamDetails() throws Exception {
        fixture.profileStatus = 503;
        long before = identities();
        var a = start();
        callback(a, "good");
        complete(a)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("OAUTH_PROVIDER_UNAVAILABLE"))
                .andExpect(
                        content()
                                .string(
                                        org.hamcrest.Matchers.not(
                                                org.hamcrest.Matchers.containsString(
                                                        "test-only-token"))));
        assertThat(identities()).isEqualTo(before);
    }

    @Test
    void emailApiFailureCannotCreateAccount() throws Exception {
        fixture.emailsStatus = 403;
        long before = identities();
        var a = start();
        callback(a, "good");
        complete(a).andExpect(status().isServiceUnavailable());
        assertThat(identities()).isEqualTo(before);
    }

    @Test
    void reducedScopesAreRejectedBeforeProfileRequests() throws Exception {
        fixture.scopes = Set.of("read:user");
        var a = start();
        callback(a, "good");
        complete(a)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("OAUTH_PROVIDER_SCOPE_MISSING"));
        assertThat(fixture.calls).isZero();
    }

    @Test
    void invalidGrantCannotCreateIdentityOrSession() throws Exception {
        long before = identities();
        var a = start();
        callback(a, "reject");
        complete(a).andExpect(status().isBadRequest());
        assertThat(identities()).isEqualTo(before);
    }

    @Test
    void invalidStateDoesNotConsumeLegitimatePendingFlow() throws Exception {
        var a = start();
        mvc.perform(
                        get("/api/v1/auth/github/callback")
                                .secure(true)
                                .param("state", "forged")
                                .param("code", "good")
                                .cookie(a.browser()))
                .andExpect(status().isSeeOther());
        assertThat(fixture.calls).isZero();
        callback(a, "good");
        complete(a).andExpect(status().isOk());
    }

    @Test
    void wrongCsrfOrOriginCannotCompleteButLegitimateBrowserCan() throws Exception {
        var a = start();
        callback(a, "good");
        mvc.perform(
                        post("/api/v1/auth/oauth/complete")
                                .secure(true)
                                .header("Origin", ORIGIN)
                                .header("X-OAuth-CSRF", "wrong")
                                .cookie(a.browser(), a.csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(
                        post("/api/v1/auth/oauth/complete")
                                .secure(true)
                                .header("Origin", "https://evil.example")
                                .header("X-OAuth-CSRF", a.csrf().getValue())
                                .cookie(a.browser(), a.csrf()))
                .andExpect(status().isForbidden());
        complete(a).andExpect(status().isOk());
    }

    @Test
    void missingWrongOrDuplicateIssuerCannotAdvanceValidBrowserFlow() throws Exception {
        var a = start();
        long before = identities();
        for (String issuer : List.of("", "https://attacker.invalid", "https://github.com/login/oauth/")) {
            var request = get("/api/v1/auth/github/callback")
                    .secure(true).param("state", a.state()).param("code", "good")
                    .cookie(a.browser());
            if (!issuer.isEmpty()) request.param("iss", issuer);
            mvc.perform(request).andExpect(status().isSeeOther());
        }
        mvc.perform(get("/api/v1/auth/github/callback").secure(true)
                        .param("state", a.state()).param("code", "good")
                        .param("iss", "https://github.com/login/oauth", "https://attacker.invalid")
                        .cookie(a.browser()))
                .andExpect(status().isSeeOther());
        assertThat(fixture.calls).isZero();
        assertThat(identities()).isEqualTo(before);
        callback(a, "good");
        complete(a).andExpect(status().isOk());
    }

    @Test
    void issuerConfigurationChangeInvalidatesPendingFlow() throws Exception {
        var a = start();
        var issuers = oauthProperties.getAuthorizationResponseIssuers();
        String original = issuers.put("github", "https://github.com/changed");
        try {
            mvc.perform(get("/api/v1/auth/github/callback").secure(true)
                            .param("state", a.state()).param("code", "good")
                            .param("iss", "https://github.com/changed").cookie(a.browser()))
                    .andExpect(status().isSeeOther());
            assertThat(fixture.calls).isZero();
        } finally {
            issuers.put("github", original);
        }
        callback(a, "good");
        complete(a).andExpect(status().isOk());
    }

    @Test
    void registrationUsesSecretPostAndOnlyLoginScopes() {
        var github = registrations.findByRegistrationId("github");
        assertThat(github.getClientAuthenticationMethod())
                .isEqualTo(ClientAuthenticationMethod.CLIENT_SECRET_POST);
        assertThat(github.getScopes()).containsExactlyInAnyOrder("read:user", "user:email");
    }

    @Test
    void runtimeContractDescribesConcreteGitHubOperations() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$.paths['/api/v1/auth/github/start'].get.operationId")
                                .value("api005_get"))
                .andExpect(
                        jsonPath("$.paths['/api/v1/auth/github/callback'].get.operationId")
                                .value("api006_get"))
                .andExpect(
                        jsonPath("$.paths['/api/v1/auth/github/callback'].get.responses['303']")
                                .exists());
    }

    private static Path keys() {
        try {
            Path dir = Files.createTempDirectory("liv140-test-");
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            var key = generator.generateKeyPair();
            Files.writeString(
                    dir.resolve("private.pem"), pem("PRIVATE KEY", key.getPrivate().getEncoded()));
            Files.writeString(
                    dir.resolve("public.pem"), pem("PUBLIC KEY", key.getPublic().getEncoded()));
            byte[] secret = new byte[32];
            new SecureRandom().nextBytes(secret);
            Files.write(dir.resolve("context.key"), secret);
            return dir;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String pem(String type, byte[] bytes) {
        return "-----BEGIN "
                + type
                + "-----\n"
                + Base64.getMimeEncoder(64, new byte[] {10}).encodeToString(bytes)
                + "\n-----END "
                + type
                + "-----\n";
    }
}
