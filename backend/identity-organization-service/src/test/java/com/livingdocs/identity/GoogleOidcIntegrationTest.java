package com.livingdocs.identity;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.livingdocs.identity.model.ExternalPrincipal;
import com.livingdocs.identity.service.ExternalIdentityService;
import com.livingdocs.identity.service.RegistrationService;
import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.*;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.*;
import com.sun.net.httpserver.HttpServer;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.oauth2.client.endpoint.*;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.*;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Real Spring OIDC signature/claim/nonce validators and persistence; only Google transport is a
 * fixture.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"db", "oauth-github", "oauth-google"})
@Import(GoogleOidcIntegrationTest.ProviderFixture.class)
@Testcontainers
class GoogleOidcIntegrationTest {
    private static final String ORIGIN = "https://localhost:3000";
    private static final String ISSUER = "https://accounts.google.com";
    private static final String CLIENT = "google-test-client";
    private static final AtomicLong IDS = new AtomicLong(1410000);
    private static final Path KEYS = keys();
    private static final RSAKey SIGNING = signingKey();
    private static final RSAKey ATTACKER = signingKey();
    private static final HttpServer JWKS = jwks();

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
        p.add("livingdocs.security.oauth.enabled", () -> "true");
        p.add("S01_OAUTH_ORIGIN", () -> ORIGIN);
        p.add("S01_GOOGLE_CLIENT_ID", () -> CLIENT);
        p.add("S01_GOOGLE_CLIENT_SECRET", () -> "test-only-google-secret");
        p.add("S01_GITHUB_CLIENT_ID", () -> "test-github-client");
        p.add("S01_GITHUB_CLIENT_SECRET", () -> "test-only-github-secret");
        p.add(
                "spring.security.oauth2.client.provider.google.jwk-set-uri",
                () -> "http://127.0.0.1:" + JWKS.getAddress().getPort() + "/jwks");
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
        String subject;
        String email;
        String defect;
        int tokenCalls;
    }

    @TestConfiguration
    static class ProviderFixture {
        @Bean
        Fixture fixture() {
            return new Fixture();
        }

        @Bean
        OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> tokens(Fixture f) {
            return grant -> {
                f.tokenCalls++;
                var request = grant.getAuthorizationExchange().getAuthorizationRequest();
                try {
                    String verifier = request.getAttribute("code_verifier");
                    assertThat(
                                    Base64.getUrlEncoder()
                                            .withoutPadding()
                                            .encodeToString(
                                                    MessageDigest.getInstance("SHA-256")
                                                            .digest(
                                                                    verifier.getBytes(
                                                                            StandardCharsets
                                                                                    .US_ASCII))))
                            .isEqualTo(request.getAdditionalParameters().get("code_challenge"));
                    if ("reject"
                            .equals(
                                    grant.getAuthorizationExchange()
                                            .getAuthorizationResponse()
                                            .getCode())) throw new IllegalArgumentException();
                    Instant now = Instant.now();
                    var claims =
                            new JWTClaimsSet.Builder()
                                    .issuer(
                                            "issuer".equals(f.defect)
                                                    ? "https://attacker.invalid"
                                                    : ISSUER)
                                    .audience(
                                            "audience".equals(f.defect) ? "another-client" : CLIENT)
                                    .subject("subject".equals(f.defect) ? null : f.subject)
                                    .issueTime(Date.from(now.minusSeconds(5)))
                                    .expirationTime(
                                            Date.from(
                                                    now.plusSeconds(
                                                            "expired".equals(f.defect)
                                                                    ? -600
                                                                    : 300)))
                                    .claim("email", "email".equals(f.defect) ? null : f.email)
                                    .claim(
                                            "email_verified",
                                            "missing-verification".equals(f.defect)
                                                    ? null
                                                    : !"unverified".equals(f.defect));
                    if (!"missing-nonce".equals(f.defect))
                        claims.claim(
                                "nonce",
                                "nonce".equals(f.defect)
                                        ? "forged"
                                        : request.getAdditionalParameters().get("nonce"));
                    var idToken =
                            new SignedJWT(
                                    new JWSHeader.Builder(JWSAlgorithm.RS256)
                                            .keyID("google-test")
                                            .build(),
                                    claims.build());
                    idToken.sign(
                            new RSASSASigner("signature".equals(f.defect) ? ATTACKER : SIGNING));
                    return OAuth2AccessTokenResponse.withToken("test-only-google-token")
                            .tokenType(OAuth2AccessToken.TokenType.BEARER)
                            .expiresIn(60)
                            .scopes(Set.of("openid", "email"))
                            .additionalParameters(
                                    "missing-id-token".equals(f.defect)
                                            ? Map.of()
                                            : Map.of(
                                                    "id_token",
                                                    "malformed-id-token".equals(f.defect)
                                                            ? "not-a-jwt"
                                                            : idToken.serialize()))
                            .build();
                } catch (Exception invalid) {
                    throw new OAuth2AuthenticationException(new OAuth2Error("invalid_grant"));
                }
            };
        }
    }

    @Autowired MockMvc mvc;
    @Autowired Fixture fixture;
    @Autowired JdbcTemplate jdbc;
    @Autowired RegistrationService registration;
    @Autowired ExternalIdentityService external;
    @Autowired ClientRegistrationRepository clientRegistrations;
    @Autowired Environment environment;
    private final ObjectMapper json = new ObjectMapper();

    record Attempt(Cookie browser, Cookie csrf, String state) {}

    @BeforeEach
    void reset() {
        fixture.subject = Long.toString(IDS.incrementAndGet());
        fixture.email = "google-" + fixture.subject + "@example.org";
        fixture.defect = "";
        fixture.tokenCalls = 0;
    }

    private Attempt start() throws Exception {
        var response =
                mvc.perform(get("/api/v1/auth/google/start").secure(true).header("Origin", ORIGIN))
                        .andExpect(status().isOk())
                        .andExpect(header().string("Cache-Control", "no-store"))
                        .andReturn()
                        .getResponse();
        var url =
                URI.create(
                        json.readTree(response.getContentAsString())
                                .path("data")
                                .path("authorizationUrl")
                                .asText());
        var params = new HashMap<String, String>();
        for (String part : url.getRawQuery().split("&")) {
            var pair = part.split("=", 2);
            params.put(pair[0], URLDecoder.decode(pair[1], StandardCharsets.UTF_8));
        }
        assertThat(params.get("scope").split(" ")).containsExactlyInAnyOrder("openid", "email");
        assertThat(params.get("code_challenge_method")).isEqualTo("S256");
        assertThat(params.get("nonce")).isNotBlank();
        assertThat(params.get("redirect_uri")).isEqualTo(ORIGIN + "/api/v1/auth/google/callback");
        return new Attempt(
                response.getCookie("__Secure-ld-oauth"),
                response.getCookie("ld_oauth_csrf"),
                params.get("state"));
    }

    private void callback(Attempt a, String code) throws Exception {
        mvc.perform(
                        get("/api/v1/auth/google/callback")
                                .secure(true)
                                .cookie(a.browser())
                                .param("state", a.state())
                                .param("code", code)
                                .param("iss", ISSUER)
                                .param("scope", "openid email")
                                .param("authuser", "0")
                                .param("prompt", "consent"))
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
    void loginReloginUsesSubjectIssuesUsableJwtAndStoresNoProviderTokens() throws Exception {
        var a = start();
        callback(a, "good");
        var response =
                complete(a)
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.code").value("LOGIN_SUCCEEDED"))
                        .andReturn()
                        .getResponse();
        String jwt =
                json.readTree(response.getContentAsString())
                        .path("data")
                        .path("accessToken")
                        .asText();
        var context =
                mvc.perform(
                                get("/api/v1/users/me/access-context")
                                        .header("Authorization", "Bearer " + jwt))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.tenantId").isEmpty())
                        .andExpect(jsonPath("$.data.tenantRoles").isEmpty())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        String id = json.readTree(context).path("data").path("identityId").asText();
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from identity.external_identities where"
                                    + " provider='google' and subject=? and identity_id=?::uuid",
                                Long.class,
                                fixture.subject,
                                id))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from identity.identities where identity_id=?::uuid"
                                        + " and password_hash is null",
                                Long.class,
                                id))
                .isEqualTo(1);
        assertThat(jdbc.queryForList("select payload from identity.oauth_contexts", String.class))
                .allSatisfy(
                        payload ->
                                assertThat(payload).doesNotContain(jwt, "test-only-google-token"));
        complete(a).andExpect(status().isBadRequest());
        long before = identities();
        fixture.email = "changed-" + fixture.email;
        fixture.defect = "unverified";
        var second = start();
        callback(second, "good");
        String jwt2 =
                json.readTree(
                                complete(second)
                                        .andExpect(status().isOk())
                                        .andReturn()
                                        .getResponse()
                                        .getContentAsString())
                        .path("data")
                        .path("accessToken")
                        .asText();
        mvc.perform(
                        get("/api/v1/users/me/access-context")
                                .header("Authorization", "Bearer " + jwt2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.identityId").value(id));
        assertThat(identities()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "signature",
                "issuer",
                "audience",
                "nonce",
                "missing-nonce",
                "expired",
                "subject",
                "email",
                "unverified",
                "missing-verification",
                "missing-id-token",
                "malformed-id-token"
            })
    void invalidSignedClaimsCannotCreateIdentityOrSession(String defect) throws Exception {
        fixture.defect = defect;
        long before = identities();
        var a = start();
        callback(a, "good");
        complete(a)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.accessToken").doesNotExist());
        assertThat(identities()).isEqualTo(before);
    }

    @Test
    void localEmailCollisionDoesNotAutoLink() throws Exception {
        registration.registerLocal(fixture.email, "StrongPassword123!");
        long before = identities();
        var a = start();
        callback(a, "good");
        complete(a)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OAUTH_ACCOUNT_CONFLICT"));
        assertThat(identities()).isEqualTo(before);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from identity.external_identities where"
                                        + " provider='google' and subject=?",
                                Long.class,
                                fixture.subject))
                .isZero();
    }

    @Test
    void sameSubjectAcrossGithubAndGoogleHasSeparateIdentities() throws Exception {
        UUID github =
                external.login(
                        new ExternalPrincipal(
                                "github",
                                "https://github.com/login/oauth/authorize",
                                fixture.subject,
                                "github-other-" + fixture.email,
                                true));
        var a = start();
        callback(a, "good");
        complete(a).andExpect(status().isOk());
        UUID google =
                jdbc.queryForObject(
                        "select identity_id from identity.external_identities where"
                                + " provider='google' and subject=?",
                        UUID.class,
                        fixture.subject);
        assertThat(google).isNotEqualTo(github);
    }

    @Test
    void githubEmailCollisionCannotCreateOrTransferGoogleLink() throws Exception {
        UUID github =
                external.login(
                        new ExternalPrincipal(
                                "github",
                                "https://github.com/login/oauth/authorize",
                                fixture.subject,
                                fixture.email,
                                true));
        long before = identities();
        var a = start();
        callback(a, "good");
        complete(a)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OAUTH_ACCOUNT_CONFLICT"));
        assertThat(identities()).isEqualTo(before);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from identity.external_identities where"
                                        + " identity_id=?",
                                Long.class,
                                github))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from identity.external_identities where"
                                        + " provider='google' and subject=?",
                                Long.class,
                                fixture.subject))
                .isZero();
    }

    @Test
    void consentDenialAndInvalidGrantAreSafeOneTimeFailures() throws Exception {
        long before = identities();
        var a = start();
        mvc.perform(
                        get("/api/v1/auth/google/callback")
                                .secure(true)
                                .cookie(a.browser())
                                .param("state", a.state())
                                .param("error", "access_denied")
                                .param("iss", ISSUER))
                .andExpect(status().isSeeOther());
        complete(a)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("OAUTH_CONSENT_DENIED"));
        complete(a).andExpect(status().isBadRequest());
        assertThat(fixture.tokenCalls).isZero();
        var b = start();
        callback(b, "reject");
        complete(b)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.accessToken").doesNotExist());
        assertThat(identities()).isEqualTo(before);
    }

    @Test
    void forgedStateIssuerDuplicateCodeAndWrongBrowserDoNotConsumePendingFlow() throws Exception {
        var a = start();
        for (String iss : List.of("", "https://attacker.invalid")) {
            var request =
                    get("/api/v1/auth/google/callback")
                            .secure(true)
                            .cookie(a.browser())
                            .param("state", a.state())
                            .param("code", "good");
            if (!iss.isEmpty()) request.param("iss", iss);
            mvc.perform(request).andExpect(status().isSeeOther());
        }
        mvc.perform(
                        get("/api/v1/auth/google/callback")
                                .secure(true)
                                .cookie(a.browser())
                                .param("state", "forged")
                                .param("code", "good")
                                .param("iss", ISSUER))
                .andExpect(status().isSeeOther());
        mvc.perform(
                        get("/api/v1/auth/google/callback")
                                .secure(true)
                                .cookie(a.browser())
                                .param("state", a.state())
                                .param("code", "good", "evil")
                                .param("iss", ISSUER))
                .andExpect(status().isSeeOther());
        mvc.perform(
                        get("/api/v1/auth/google/callback")
                                .secure(true)
                                .param("state", a.state())
                                .param("code", "good")
                                .param("iss", ISSUER))
                .andExpect(status().isSeeOther());
        assertThat(fixture.tokenCalls).isZero();
        callback(a, "good");
        mvc.perform(
                        post("/api/v1/auth/oauth/complete")
                                .secure(true)
                                .cookie(a.browser(), a.csrf())
                                .header("Origin", ORIGIN)
                                .header("X-OAuth-CSRF", "forged"))
                .andExpect(status().isForbidden());
        mvc.perform(
                        post("/api/v1/auth/oauth/complete")
                                .secure(true)
                                .cookie(a.browser(), a.csrf())
                                .header("Origin", "https://evil.invalid")
                                .header("X-OAuth-CSRF", a.csrf().getValue()))
                .andExpect(status().isForbidden());
        complete(a).andExpect(status().isOk());
    }

    @Test
    void expiredPendingAndVerifiedContextsCannotCreateSession() throws Exception {
        long before = identities();
        for (boolean verified : new boolean[] {false, true}) {
            var a = start();
            if (verified) callback(a, "good");
            adminJdbc()
                    .update(
                            "update identity.oauth_contexts set expires_at=now()-interval '1"
                                + " minute' where id=?",
                            UUID.fromString(a.browser().getValue().split("\\.")[0]));
            if (!verified) callback(a, "good");
            complete(a)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.data.accessToken").doesNotExist());
        }
        assertThat(identities()).isEqualTo(before);
    }

    @Test
    void inactiveLinkedIdentityCannotLogin() throws Exception {
        UUID identity =
                external.login(
                        new ExternalPrincipal(
                                "google", ISSUER, fixture.subject, fixture.email, true));
        adminJdbc()
                .update(
                        "update identity.identities set status='INACTIVE' where identity_id=?",
                        identity);
        var a = start();
        callback(a, "good");
        complete(a)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.accessToken").doesNotExist());
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from identity.refresh_sessions where"
                                    + " identity_id=?",
                                Long.class,
                                identity))
                .isZero();
    }

    @Test
    void epochChangeAfterVerifiedGoogleCallbackCannotCreateSession() throws Exception {
        UUID identity =
                external.login(
                        new ExternalPrincipal(
                                "google", ISSUER, fixture.subject, fixture.email, true));
        var a = start();
        callback(a, "good");
        adminJdbc()
                .update(
                        "update identity.identities set authn_version=authn_version+1 where"
                            + " identity_id=?",
                        identity);
        complete(a)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.data.accessToken").doesNotExist());
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from identity.refresh_sessions where"
                                    + " identity_id=?",
                                Long.class,
                                identity))
                .isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"server_error", "temporarily_unavailable"})
    void providerErrorsNeverLeakDetailsOrCreateSession(String error) throws Exception {
        var a = start();
        long before = identities();
        mvc.perform(
                        get("/api/v1/auth/google/callback")
                                .secure(true)
                                .cookie(a.browser())
                                .param("state", a.state())
                                .param("iss", ISSUER)
                                .param("error", error)
                                .param("error_description", "test-only-upstream-private-detail"))
                .andExpect(status().isSeeOther())
                .andExpect(header().string("Location", ORIGIN + "/auth/oauth/complete"));
        String response =
                complete(a)
                        .andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.code").value("OAUTH_REQUEST_INVALID"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        assertThat(response)
                .doesNotContain("test-only-upstream-private-detail", "test-only-google-token");
        assertThat(identities()).isEqualTo(before);
        assertThat(fixture.tokenCalls).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"state", "iss", "code"})
    void duplicateProtocolParametersDoNotConsumeValidFlow(String key) throws Exception {
        var a = start();
        mvc.perform(
                        get("/api/v1/auth/google/callback")
                                .secure(true)
                                .cookie(a.browser())
                                .param("state", a.state())
                                .param("iss", ISSUER)
                                .param("code", "good")
                                .param(key, "forged"))
                .andExpect(status().isSeeOther());
        assertThat(fixture.tokenCalls).isZero();
        callback(a, "good");
        complete(a).andExpect(status().isOk());
    }

    private static JdbcTemplate adminJdbc() {
        return new JdbcTemplate(
                new DriverManagerDataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword()));
    }

    @Test
    void googleProfileUsesFixedEndpointsAndRetainsIssuerValidationAlongsideGithub() {
        assertThat(environment.getProperty("spring.security.oauth2.client.provider.google.issuer-uri"))
                .isNull();
        var google = clientRegistrations.findByRegistrationId("google");
        assertThat(google).isNotNull();
        assertThat(google.getProviderDetails().getIssuerUri()).isEqualTo(ISSUER);
        assertThat(google.getProviderDetails().getAuthorizationUri())
                .isEqualTo(ISSUER + "/o/oauth2/v2/auth");
        assertThat(google.getProviderDetails().getTokenUri())
                .isEqualTo("https://oauth2.googleapis.com/token");
        assertThat(clientRegistrations.findByRegistrationId("github")).isNotNull();
    }

    @Test
    void passwordLoginWorksAfterGoogleTokenExchangeFails() throws Exception {
        String password = "StrongPassword123!";
        registration.registerLocal(fixture.email, password);
        var attempt = start();
        callback(attempt, "reject");
        complete(attempt).andExpect(status().isBadRequest());

        mvc.perform(
                        post("/api/v1/auth/login")
                                .contentType("application/json")
                                .content(json.writeValueAsString(
                                        Map.of("email", fixture.email, "password", password))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").isString());
    }

    @Test
    void runtimeContractPublishesGoogleOperations() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$.paths['/api/v1/auth/google/start'].get.operationId")
                                .value("OAuthGoogleStart"))
                .andExpect(
                        jsonPath("$.paths['/api/v1/auth/google/start'].get.responses['403']"
                                        + ".content['application/problem+json'].schema['\u0024ref']")
                                .value("#/components/schemas/Problem"))
                .andExpect(
                        jsonPath("$.paths['/api/v1/auth/google/callback'].get.responses['303']"
                                        + ".headers.Location.schema.format")
                                .value("uri"));
    }

    @AfterAll
    static void close() {
        JWKS.stop(0);
    }

    private static RSAKey signingKey() {
        try {
            return new RSAKeyGenerator(2048).keyID("google-test").generate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static HttpServer jwks() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(
                    "/jwks",
                    exchange -> {
                        byte[] body =
                                new JWKSet(SIGNING.toPublicJWK())
                                        .toString()
                                        .getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "application/json");
                        exchange.sendResponseHeaders(200, body.length);
                        try (var out = exchange.getResponseBody()) {
                            out.write(body);
                        }
                    });
            server.start();
            return server;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Path keys() {
        try {
            var dir = Files.createTempDirectory("google-oidc-test-");
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            var pair = generator.generateKeyPair();
            Files.writeString(
                    dir.resolve("private.pem"), pem("PRIVATE KEY", pair.getPrivate().getEncoded()));
            Files.writeString(
                    dir.resolve("public.pem"), pem("PUBLIC KEY", pair.getPublic().getEncoded()));
            byte[] key = new byte[32];
            new SecureRandom().nextBytes(key);
            Files.write(dir.resolve("context.key"), key);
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
