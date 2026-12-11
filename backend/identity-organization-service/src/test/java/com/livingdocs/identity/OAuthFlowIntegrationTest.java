package com.livingdocs.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.oauth2.core.AuthorizationGrantType.AUTHORIZATION_CODE;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import static java.util.concurrent.TimeUnit.SECONDS;

import com.livingdocs.identity.config.OAuthProperties;
import com.livingdocs.identity.dto.response.OAuthLinkResponse;
import com.livingdocs.identity.dto.response.OAuthReauthenticationResponse;
import com.livingdocs.identity.exception.InvalidCredentialsException;
import com.livingdocs.identity.exception.OAuthException;
import com.livingdocs.identity.exception.SessionException;
import com.livingdocs.identity.model.ExternalPrincipal;
import com.livingdocs.identity.repository.ExternalIdentityRepository;
import com.livingdocs.identity.repository.IdentityRepository;
import com.livingdocs.identity.repository.OAuthContextRepository;
import com.livingdocs.identity.repository.RefreshSessionRepository;
import com.livingdocs.identity.security.OAuthContextCodec;
import com.livingdocs.identity.security.RedisSessionRateLimiter;
import com.livingdocs.identity.service.ExternalIdentityService;
import com.livingdocs.identity.service.OAuthFlowService;
import com.livingdocs.identity.service.RegistrationService;
import com.livingdocs.identity.service.SessionLifecycleService;
import com.livingdocs.identity.service.impl.OAuthFlowServiceImpl.LoginCompletion;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken.TokenType;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.function.Function;

@SpringBootTest
@Import(OAuthFlowIntegrationTest.Clients.class)
@AutoConfigureMockMvc
@ActiveProfiles("db")
@Testcontainers
class OAuthFlowIntegrationTest {
    private static final String ORIGIN = "https://localhost:3000";
    private static final String PASSWORD = "A-secure-password-123";

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17")
                    .withDatabaseName("livingdocs")
                    .withUsername("postgres")
                    .withPassword("postgres")
                    .withInitScript("s01-test-schema.sql");

    @Container
    static final GenericContainer<?> REDIS =
            new GenericContainer<>("redis:8.2-alpine").withExposedPorts(6379);

    private static final TestSecrets TEST_SECRETS = testSecrets();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("livingdocs.security.session.cookie-secure", () -> "true");
        registry.add("livingdocs.security.oauth.enabled", () -> "true");
        registry.add("livingdocs.security.oauth.origin", () -> ORIGIN);
        registry.add(
                "livingdocs.security.oauth.completion-uri", () -> ORIGIN + "/auth/oauth/complete");
        registry.add("livingdocs.security.oauth.key-path", () -> TEST_SECRETS.pepper().toString());
        registry.add("DB_URL", POSTGRES::getJdbcUrl);
        registry.add("DB_SCHEMA", () -> "identity");
        registry.add("DB_USERNAME", () -> "ld_s01_app");
        registry.add("DB_PASSWORD", () -> "test_app_password");
        registry.add("FLYWAY_USERNAME", POSTGRES::getUsername);
        registry.add("FLYWAY_PASSWORD", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", REDIS::getFirstMappedPort);
        registry.add(
                "livingdocs.security.login.rate-limit.pepper-path",
                () -> TEST_SECRETS.pepper().toString());
        registry.add(
                "livingdocs.security.jwt.private-key-path",
                () -> TEST_SECRETS.privateKey().toString());
        registry.add(
                "livingdocs.security.jwt.public-key-path",
                () -> TEST_SECRETS.publicKey().toString());
        registry.add("livingdocs.security.session.allowed-origins", () -> ORIGIN);
    }

    @TestConfiguration
    static class Clients {
        @Bean
        OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> fixtureToken() {
            return request -> {
                assertThat(
                                (String)
                                        request.getAuthorizationExchange()
                                                .getAuthorizationRequest()
                                                .getAttribute("code_verifier"))
                        .matches("[A-Za-z0-9._~-]{43,128}");
                var exchange = request.getAuthorizationExchange();
                String verifier = exchange.getAuthorizationRequest().getAttribute("code_verifier");
                String challenge =
                        Base64.getUrlEncoder()
                                .withoutPadding()
                                .encodeToString(
                                        HexFormat.of().parseHex(OAuthContextCodec.hash(verifier)));
                if (!challenge.equals(
                                exchange.getAuthorizationRequest()
                                        .getAdditionalParameters()
                                        .get("code_challenge"))
                        || "invalid-pkce".equals(exchange.getAuthorizationResponse().getCode())) {
                    throw new OAuth2AuthenticationException("invalid_grant");
                }
                return OAuth2AccessTokenResponse.withToken("fixture-token")
                        .tokenType(TokenType.BEARER)
                        .expiresIn(60)
                        .build();
            };
        }

        @Bean
        OAuth2UserService<OAuth2UserRequest, OAuth2User> fixtureUser() {
            return request -> {
                assertThat(request.getAccessToken().getTokenValue()).isEqualTo("fixture-token");
                String id = UUID.randomUUID().toString();
                return new DefaultOAuth2User(
                        Set.of(new SimpleGrantedAuthority("USER")),
                        Map.of("id", id, "email", id + "@example.org", "email_verified", true),
                        "id");
            };
        }

        @Bean
        ClientRegistrationRepository clients() {
            return new org.springframework.security.oauth2.client.registration
                    .InMemoryClientRegistrationRepository(
                    ClientRegistration.withRegistrationId("fixture")
                            .clientId("fixture-client")
                            .clientSecret("fixture-secret")
                            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                            .redirectUri(ORIGIN + "/api/v1/auth/fixture/callback")
                            .scope("email")
                            .authorizationUri("https://provider.invalid/authorize")
                            .tokenUri("https://provider.invalid/token")
                            .userInfoUri("https://provider.invalid/user")
                            .userNameAttributeName("id")
                            .build(),
                    ClientRegistration.withRegistrationId("fixture-oidc")
                            .clientId("oidc-client")
                            .clientSecret("fixture-secret")
                            .authorizationGrantType(AUTHORIZATION_CODE)
                            .redirectUri(ORIGIN + "/api/v1/auth/fixture-oidc/callback")
                            .scope("openid", "email")
                            .authorizationUri("https://provider.invalid/authorize")
                            .tokenUri("https://provider.invalid/token")
                            .userInfoUri("https://provider.invalid/user")
                            .userNameAttributeName("sub")
                            .issuerUri("https://provider.invalid/issuer")
                            .jwkSetUri("https://provider.invalid/jwks")
                            .build());
        }
    }

    @Autowired OAuthFlowService flow;
    @Autowired ExternalIdentityService external;
    @Autowired ExternalIdentityRepository externalRepository;
    @Autowired IdentityRepository identities;

    @Autowired OAuth2AuthorizationRequestResolver resolver;

    @Autowired OAuthContextRepository contexts;
    @Autowired MockMvc mvc;
    @Autowired RegistrationService registration;
    @Autowired SessionLifecycleService sessions;
    @Autowired RefreshSessionRepository refreshRepository;
    @Autowired RedisSessionRateLimiter sessionRateLimiter;
    @Autowired TransactionTemplate transactionTemplate;
    @Autowired JdbcTemplate jdbc;
    @Autowired com.livingdocs.identity.security.JwtTokenIssuer jwtTokens;
    @Autowired ClientRegistrationRepository clientRegistrations;

    private JdbcTemplate adminJdbc() {
        return new JdbcTemplate(
                new org.springframework.jdbc.datasource.DriverManagerDataSource(
                        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
    }

    @Test
    void newOAuthIdentityHasNoPasswordOrRolesAndReloginUsesSubject() {
        String subject = UUID.randomUUID().toString(), email = subject + "@example.org";
        var p = new ExternalPrincipal("fixture", "https://provider.invalid", subject, email, true);
        UUID id = external.login(p);
        assertThat(identities.findById(id).orElseThrow().passwordHashForVerification()).isNull();
        assertThat(
                        external.login(
                                new ExternalPrincipal(
                                        "fixture",
                                        p.issuer(),
                                        subject,
                                        "changed@example.org",
                                        false)))
                .isEqualTo(id);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from identity.tenant_memberships where"
                                        + " identity_id=?",
                                Integer.class,
                                id))
                .isZero();
    }

    @Test
    void collisionNeverLinksByEmail() {
        String email = UUID.randomUUID() + "@example.org";
        UUID local = registration.registerLocal(email, PASSWORD);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                external.login(
                                        new ExternalPrincipal(
                                                "fixture",
                                                "issuer",
                                                UUID.randomUUID().toString(),
                                                email,
                                                true)))
                .isInstanceOf(OAuthException.class);
        assertThat(identities.findById(local)).isPresent();
    }

    @Test
    void unverifiedAndMissingEmailDoNotCreateIdentity() {
        for (String email : new String[] {null, "not-an-email", "person@example.org"})
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () ->
                                    external.login(
                                            new ExternalPrincipal(
                                                    "fixture",
                                                    "issuer",
                                                    UUID.randomUUID().toString(),
                                                    email,
                                                    false)))
                    .isInstanceOf(OAuthException.class);
    }

    @Test
    void sameSubjectAcrossProvidersAndIssuersIsSeparate() {
        String subject = UUID.randomUUID().toString();
        UUID a =
                external.login(
                        new ExternalPrincipal(
                                "one",
                                "issuer1",
                                subject,
                                UUID.randomUUID() + "@example.org",
                                true));
        UUID b =
                external.login(
                        new ExternalPrincipal(
                                "two",
                                "issuer1",
                                subject,
                                UUID.randomUUID() + "@example.org",
                                true));
        UUID c =
                external.login(
                        new ExternalPrincipal(
                                "one",
                                "issuer2",
                                subject,
                                UUID.randomUUID() + "@example.org",
                                true));
        assertThat(a).isNotEqualTo(b).isNotEqualTo(c);
    }

    @Test
    void explicitLinkCannotTransferAnotherIdentity() {
        var p =
                new ExternalPrincipal(
                        "fixture",
                        "issuer",
                        UUID.randomUUID().toString(),
                        UUID.randomUUID() + "@example.org",
                        true);
        UUID owner = external.login(p),
                other = registration.registerLocal(UUID.randomUUID() + "@example.org", PASSWORD);
        external.link(owner, p);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> external.link(other, p))
                .isInstanceOf(OAuthException.class);
    }

    private record Attempt(
            MockHttpServletRequest request, MockHttpServletResponse response, String csrf) {}

    private Attempt attempt() {
        return attempt("LOGIN", null, null, null);
    }

    private Attempt attempt(
            String purpose,
            UUID actor,
            String proof,
            SessionLifecycleService.BrowserSession session) {
        return attempt(purpose, actor, proof, session, "fixture");
    }

    private Attempt attempt(
            String purpose,
            UUID actor,
            String proof,
            SessionLifecycleService.BrowserSession session,
            String provider) {
        var req = new MockHttpServletRequest("GET", "/api/v1/auth/" + provider + "/start");
        req.addHeader("Origin", ORIGIN);
        req.setScheme("https");
        req.setSecure(true);
        var a = resolver.resolve(req, provider);
        assertThat(a.getAdditionalParameters())
                .containsKey("code_challenge")
                .containsEntry("code_challenge_method", "S256");
        var response = new MockHttpServletResponse();
        if (session != null) {
            req.setCookies(
                    new Cookie("ld_refresh", session.refreshToken()),
                    new Cookie("ld_csrf", session.csrfToken()));
            req.addHeader("X-CSRF-Token", session.csrfToken());
        }
        flow.start(a, purpose, actor, proof, req, response);
        var callback = new MockHttpServletRequest("GET", "/api/v1/auth/" + provider + "/callback");
        callback.addParameter("state", a.getState());
        callback.addParameter("code", "fixture-code");
        String binding =
                response.getHeaders("Set-Cookie").stream()
                        .filter(v -> v.startsWith("__Secure-ld-oauth="))
                        .findFirst()
                        .orElseThrow()
                        .split(";", 2)[0]
                        .substring("__Secure-ld-oauth=".length());
        String csrf =
                response.getHeaders("Set-Cookie").stream()
                        .filter(v -> v.startsWith("ld_oauth_csrf="))
                        .findFirst()
                        .orElseThrow()
                        .split(";", 2)[0]
                        .substring("ld_oauth_csrf=".length());
        callback.setCookies(
                new Cookie("__Secure-ld-oauth", binding), new Cookie("ld_oauth_csrf", csrf));
        return new Attempt(callback, response, csrf);
    }

    private void verify(Attempt a, String subject) {
        flow.claim(a.request());
        flow.verified(
                a.request(),
                new DefaultOAuth2User(
                        Set.of(new SimpleGrantedAuthority("USER")),
                        Map.of(
                                "id",
                                subject,
                                "email",
                                subject + "@example.org",
                                "email_verified",
                                true),
                        "id"));
    }

    @Test
    void callbackCompletionCreatesSessionAndCannotReplay() {
        var a = attempt();
        verify(a, UUID.randomUUID().toString());
        a.request().addHeader("Origin", ORIGIN);
        a.request().addHeader("X-OAuth-CSRF", a.csrf());
        var done = (LoginCompletion) flow.complete(a.request(), a.response());
        assertThat(done.response().getAccessToken()).isNotBlank();
        assertThat(done.session().refreshToken()).isNotBlank();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> flow.complete(a.request(), a.response()))
                .isInstanceOf(OAuthException.class);
    }

    @Test
    void invalidStateAndWrongBrowserAreRejectedBeforeProviderExchange() {
        var a = attempt();
        a.request().setParameter("state", "wrong");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> flow.claim(a.request()))
                .isInstanceOf(OAuthException.class);
        var b = attempt();
        b.request().setCookies();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> flow.claim(b.request()))
                .isInstanceOf(OAuthException.class);
    }

    @Test
    void callbackDuplicateStateAndProviderMismatchAreRejected() {
        var a = attempt();
        a.request().addParameter("state", "duplicate");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> flow.claim(a.request()))
                .isInstanceOf(OAuthException.class);
        var b = attempt();
        b.request().setRequestURI("/api/v1/auth/other/callback");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> flow.claim(b.request()))
                .isInstanceOf(OAuthException.class);
    }

    @Test
    void completionRequiresOriginCsrfAndExpiry() {
        var a = attempt();
        verify(a, UUID.randomUUID().toString());
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> flow.complete(a.request(), a.response()))
                .isInstanceOf(com.livingdocs.identity.exception.SessionException.class);
        a.request().addHeader("Origin", ORIGIN);
        a.request().addHeader("X-OAuth-CSRF", "wrong");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> flow.complete(a.request(), a.response()))
                .isInstanceOf(com.livingdocs.identity.exception.SessionException.class);
    }

    @Test
    void claimedCallbackCannotBeClaimedAgain() {
        var a = attempt();
        flow.claim(a.request());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> flow.claim(a.request()))
                .isInstanceOf(OAuthException.class);
    }

    @Test
    void revokedSessionCannotBeUsedForLinking() {
        UUID id = registration.registerLocal(UUID.randomUUID() + "@example.org", PASSWORD);
        var session = sessions.create(id, 0);
        assertThat(sessions.requireActive(id, session.refreshToken(), session.csrfToken()))
                .isNotNull();
        sessions.logout(session.refreshToken(), session.csrfToken());
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                sessions.requireActive(
                                        id, session.refreshToken(), session.csrfToken()))
                .isInstanceOf(SessionException.class);
    }

    @Test
    void inactiveIdentityCannotLoginThroughExistingExternalLink() {
        var p =
                new ExternalPrincipal(
                        "fixture",
                        "issuer",
                        UUID.randomUUID().toString(),
                        UUID.randomUUID() + "@example.org",
                        true);
        UUID id = external.login(p);
        adminJdbc()
                .update("update identity.identities set status='DISABLED' where identity_id=?", id);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> external.login(p))
                .isInstanceOf(OAuthException.class);
    }

    @Test
    void httpStartRequiresOriginAndCallbackRejectsForgedState() throws Exception {
        mvc.perform(get("/api/v1/auth/fixture/start").secure(true))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/auth/fixture/start").secure(true).header("Origin", ORIGIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authorizationUrl").exists())
                .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(
                        get("/api/v1/auth/fixture/callback")
                                .secure(true)
                                .param("code", "bad")
                                .param("state", "forged"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void encryptedContextRejectsTamperingAndDifferentContextId() throws Exception {
        var props = new OAuthProperties();
        props.setKeyPath(TEST_SECRETS.pepper().toString());
        var codec = new OAuthContextCodec(props);
        UUID id = UUID.randomUUID();
        String sealed = codec.seal(id, Map.of("verifier", "secret"));
        assertThat(sealed).doesNotContain("secret");
        assertThat(codec.open(id, sealed, Map.class)).containsEntry("verifier", "secret");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> codec.open(UUID.randomUUID(), sealed, Map.class))
                .isInstanceOf(OAuthException.class);
    }

    @Test
    void expiredContextCannotBeClaimed() {
        var a = attempt();
        String binding = a.request().getCookies()[0].getValue();
        jdbc.update(
                "update identity.oauth_contexts set expires_at=now()-interval '1 minute' where"
                        + " id=?",
                UUID.fromString(binding.split("\\.")[0]));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> flow.claim(a.request()))
                .isInstanceOf(OAuthException.class);
    }

    @Test
    void globalOAuthTablesHaveRlsAndAppIsNotBypassRole() {
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from pg_tables where schemaname='identity' and"
                                    + " tablename in ('external_identities','oauth_contexts') and"
                                    + " rowsecurity",
                                Integer.class))
                .isEqualTo(2);
        assertThat(
                        jdbc.queryForObject(
                                "select rolbypassrls from pg_roles where rolname=current_user",
                                Boolean.class))
                .isFalse();
    }

    @Test
    void concurrentLoginKeepsOneIdentityAndOneExternalSubject() throws Exception {
        var p =
                new ExternalPrincipal(
                        "fixture",
                        "issuer",
                        UUID.randomUUID().toString(),
                        UUID.randomUUID() + "@example.org",
                        true);
        var gate = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<UUID> operation =
                    () -> {
                        gate.await();
                        try {
                            return external.login(p);
                        } catch (DataIntegrityViolationException conflict) {
                            return external.login(p);
                        }
                    };
            var first = executor.submit(operation);
            var second = executor.submit(operation);
            gate.countDown();
            assertThat(first.get()).isEqualTo(second.get());
        }
    }

    private MockHttpServletRequest sessionRequest(SessionLifecycleService.BrowserSession session) {
        var req = new MockHttpServletRequest();
        req.addHeader("Origin", ORIGIN);
        req.addHeader("X-CSRF-Token", session.csrfToken());
        req.setCookies(
                new Cookie("ld_refresh", session.refreshToken()),
                new Cookie("ld_csrf", session.csrfToken()));
        return req;
    }

    private void attachSession(Attempt a, SessionLifecycleService.BrowserSession session) {
        var old = a.request().getCookies();
        a.request()
                .setCookies(
                        old[0],
                        old[1],
                        new Cookie("ld_refresh", session.refreshToken()),
                        new Cookie("ld_csrf", session.csrfToken()));
        a.request().addHeader("Origin", ORIGIN);
        a.request().addHeader("X-CSRF-Token", session.csrfToken());
        a.request().addHeader("X-OAuth-CSRF", a.csrf());
    }

    @Test
    void linkNeedsFreshProofAndRejectsReplay() {
        UUID actor = registration.registerLocal(UUID.randomUUID() + "@example.org", PASSWORD);
        var session = sessions.create(actor, 0);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> attempt("LINK", actor, "not-a-proof", session))
                .isInstanceOf(OAuthException.class);
        String proof = flow.reauthenticate(actor, PASSWORD, sessionRequest(session));
        var a = attempt("LINK", actor, proof, session);
        String subject = UUID.randomUUID().toString();
        verify(a, subject);
        attachSession(a, session);
        assertThat(flow.complete(a.request(), a.response())).isInstanceOf(OAuthLinkResponse.class);
        assertThat(
                        external.owns(
                                actor,
                                new ExternalPrincipal(
                                        "fixture",
                                        "https://provider.invalid/authorize",
                                        subject,
                                        null,
                                        false)))
                .isTrue();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> attempt("LINK", actor, proof, session))
                .isInstanceOf(OAuthException.class);
    }

    @Test
    void logoutDuringConsentPreventsLinkCompletion() {
        UUID actor = registration.registerLocal(UUID.randomUUID() + "@example.org", PASSWORD);
        var session = sessions.create(actor, 0);
        String proof = flow.reauthenticate(actor, PASSWORD, sessionRequest(session));
        var a = attempt("LINK", actor, proof, session);
        String subject = UUID.randomUUID().toString();
        verify(a, subject);
        attachSession(a, session);
        sessions.logout(session.refreshToken(), session.csrfToken());
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> flow.complete(a.request(), a.response()))
                .isInstanceOf(SessionException.class);
        assertThat(
                        external.owns(
                                actor,
                                new ExternalPrincipal(
                                        "fixture",
                                        "https://provider.invalid/authorize",
                                        subject,
                                        null,
                                        false)))
                .isFalse();
    }

    @Test
    void springOAuthFilterExchangesCodeAndCompletesWithoutSessionTokenInRedirect()
            throws Exception {
        var a = attempt();
        var callback =
                mvc.perform(
                                get("/api/v1/auth/fixture/callback")
                                        .secure(true)
                                        .param("state", a.request().getParameter("state"))
                                        .param("code", "fixture-code")
                                        .cookie(a.request().getCookies()))
                        .andExpect(status().isSeeOther())
                        .andExpect(header().string("Location", ORIGIN + "/auth/oauth/complete"))
                        .andReturn();
        assertThat(callback.getRequest().getSession(false)).isNull();
        mvc.perform(
                        MockMvcRequestBuilders.post("/api/v1/auth/oauth/complete")
                                .secure(true)
                                .header("Origin", ORIGIN)
                                .header("X-OAuth-CSRF", a.csrf())
                                .cookie(a.request().getCookies()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").isString())
                .andExpect(jsonPath("$.data.expiresIn").value(900));
    }

    @Test
    void runtimeOpenApiDescribesProtocolCallbackAndTypedCompletion() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$.paths['/api/v1/auth/{provider}/callback'].get.responses['303']")
                                .exists())
                .andExpect(
                        jsonPath(
                                        "$.paths['/api/v1/auth/oauth/complete'].post.responses['200'].content['application/json'].schema.oneOf.length()")
                                .value(3));
    }

    @Test
    void sameOriginBrowserGetCanStartWithoutOriginHeader() throws Exception {
        mvc.perform(
                        get("/api/v1/auth/fixture/start")
                                .secure(true)
                                .header("Sec-Fetch-Site", "same-origin"))
                .andExpect(status().isOk());
        mvc.perform(
                        get("/api/v1/auth/fixture/start")
                                .secure(true)
                                .header("Sec-Fetch-Site", "cross-site"))
                .andExpect(status().isForbidden());
    }

    @Test
    void providerPkceRejectionAndDeniedConsentNeverCreateIdentityOrSession() throws Exception {
        for (String code : new String[] {"invalid-pkce", "denied"}) {
            var a = attempt();
            long before = identities.count();
            var builder =
                    get("/api/v1/auth/fixture/callback")
                            .secure(true)
                            .param("state", a.request().getParameter("state"))
                            .cookie(a.request().getCookies());
            if (code.equals("denied")) builder.param("error", "access_denied");
            else builder.param("code", code);
            mvc.perform(builder).andExpect(status().isBadRequest());
            assertThat(identities.count()).isEqualTo(before);
            UUID id = UUID.fromString(a.request().getCookies()[0].getValue().split("\\.")[0]);
            assertThat(contexts.findById(id).orElseThrow().getStatus()).isEqualTo("FAILED");
            assertThat(contexts.findById(id).orElseThrow().getPayload()).isEmpty();
        }
    }

    @Test
    void issuerMismatchUnknownQueryAndDuplicateCookieAreRejected() {
        var a = attempt();
        a.request().setParameter("iss", "https://attacker.invalid");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> flow.claim(a.request()))
                .isInstanceOf(OAuthException.class);
        var b = attempt();
        b.request().setParameter("redirect_uri", "https://attacker.invalid");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> flow.claim(b.request()))
                .isInstanceOf(OAuthException.class);
        var c = attempt();
        var cookie = c.request().getCookies()[0];
        c.request().setCookies(cookie, cookie);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> flow.claim(c.request()))
                .isInstanceOf(OAuthException.class);
    }

    @Test
    void callbackReplayIsAtomicAcrossTwoThreads() throws Exception {
        var a = attempt();
        var b = new MockHttpServletRequest("GET", a.request().getRequestURI());
        b.addParameter("state", a.request().getParameter("state"));
        b.addParameter("code", "fixture-code");
        b.setCookies(a.request().getCookies());
        var gate = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Function<HttpServletRequest, Boolean> claim =
                    req -> {
                        try {
                            gate.await();
                            flow.claim(req);
                            return true;
                        } catch (OAuthException expected) {
                            return false;
                        } catch (InterruptedException interrupted) {
                            throw new IllegalStateException(interrupted);
                        }
                    };
            var first = executor.submit(() -> claim.apply(a.request()));
            var second = executor.submit(() -> claim.apply(b));
            gate.countDown();
            assertThat(List.of(first.get(20, SECONDS), second.get(20, SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        }
    }

    @Test
    void concurrentCompletionUsesDatabaseWinnerWithoutDuplicateIdentity() throws Exception {
        String subject = UUID.randomUUID().toString();
        var a = attempt();
        var b = attempt();
        verify(a, subject);
        verify(b, subject);
        for (var v : List.of(a, b)) {
            v.request().addHeader("Origin", ORIGIN);
            v.request().addHeader("X-OAuth-CSRF", v.csrf());
        }
        var gate = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Function<Attempt, String> complete =
                    v -> {
                        try {
                            gate.await();
                            var result = (LoginCompletion) flow.complete(v.request(), v.response());
                            return com.nimbusds.jwt.SignedJWT.parse(
                                            result.response().getAccessToken())
                                    .getJWTClaimsSet()
                                    .getSubject();
                        } catch (Exception ex) {
                            throw new IllegalStateException(ex);
                        }
                    };
            var first = executor.submit(() -> complete.apply(a));
            var second = executor.submit(() -> complete.apply(b));
            gate.countDown();
            assertThat(first.get(20, SECONDS)).isEqualTo(second.get(20, SECONDS));
        }
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from identity.external_identities where subject=?",
                                Integer.class,
                                subject))
                .isEqualTo(1);
    }

    @Test
    void proofExpiresAndCannotCrossBrowserSession() {
        UUID actor = registration.registerLocal(UUID.randomUUID() + "@example.org", PASSWORD);
        var one = sessions.create(actor, 0);
        var two = sessions.create(actor, 0);
        String proof = flow.reauthenticate(actor, PASSWORD, sessionRequest(one));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> attempt("LINK", actor, proof, two))
                .isInstanceOf(OAuthException.class);
        jdbc.update(
                "update identity.oauth_contexts set expires_at=now()-interval '1 minute' where"
                        + " proof_hash=?",
                OAuthContextCodec.hash(proof));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> attempt("LINK", actor, proof, one))
                .isInstanceOf(OAuthException.class);
    }

    @Test
    void oauthReauthenticationRequiresAnAlreadyLinkedSubject() {
        UUID actor = registration.registerLocal(UUID.randomUUID() + "@example.org", PASSWORD);
        var session = sessions.create(actor, 0);
        String subject = UUID.randomUUID().toString();
        external.link(
                actor,
                new ExternalPrincipal(
                        "fixture", "https://provider.invalid/authorize", subject, null, false));
        var a = attempt("REAUTH", actor, null, session);
        verify(a, subject);
        attachSession(a, session);
        var proof = (OAuthReauthenticationResponse) flow.complete(a.request(), a.response());
        assertThat(proof.getProof()).isNotBlank();
        var b = attempt("REAUTH", actor, null, session);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> verify(b, UUID.randomUUID().toString()))
                .isInstanceOf(OAuthException.class);
    }

    @Test
    void completionExpiryAndWrongBoundCsrfPreventSessionCreation() {
        var a = attempt();
        verify(a, UUID.randomUUID().toString());
        a.request().addHeader("Origin", ORIGIN);
        String different = OAuthContextCodec.secret();
        var browser = a.request().getCookies()[0];
        a.request().setCookies(browser, new Cookie("ld_oauth_csrf", different));
        a.request().addHeader("X-OAuth-CSRF", different);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> flow.complete(a.request(), a.response()))
                .isInstanceOf(OAuthException.class);
        var b = attempt();
        verify(b, UUID.randomUUID().toString());
        b.request().addHeader("Origin", ORIGIN);
        b.request().addHeader("X-OAuth-CSRF", b.csrf());
        jdbc.update(
                "update identity.oauth_contexts set expires_at=now()-interval '1 second' where"
                        + " id=?",
                UUID.fromString(b.request().getCookies()[0].getValue().split("\\.")[0]));
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> flow.complete(b.request(), b.response()))
                .isInstanceOf(OAuthException.class);
    }

    @Test
    void refreshedAndWrongActorSessionsCannotUseSpentRefreshTokenForProof() {
        UUID actor = registration.registerLocal(UUID.randomUUID() + "@example.org", PASSWORD);
        var session = sessions.create(actor, 0);
        sessions.refresh(session.refreshToken(), session.csrfToken());
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> flow.reauthenticate(actor, PASSWORD, sessionRequest(session)))
                .isInstanceOf(SessionException.class);
        var other =
                sessions.create(
                        registration.registerLocal(UUID.randomUUID() + "@example.org", PASSWORD),
                        0);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> flow.reauthenticate(actor, PASSWORD, sessionRequest(other)))
                .isInstanceOf(SessionException.class);
    }

    @Test
    void badPasswordAndUnauthenticatedLinkAreDenied() throws Exception {
        UUID actor = registration.registerLocal(UUID.randomUUID() + "@example.org", PASSWORD);
        var session = sessions.create(actor, 0);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> flow.reauthenticate(actor, "incorrect", sessionRequest(session)))
                .isInstanceOf(InvalidCredentialsException.class);
        mvc.perform(
                        MockMvcRequestBuilders.post("/api/v1/auth/fixture/link/start")
                                .contentType("application/json")
                                .content("{\"proof\":\"no-proof\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void oidcPrincipalUsesConfiguredIssuerAndStableSub() {
        var a = attempt();
        flow.claim(a.request());
        String subject = UUID.randomUUID().toString();
        var idToken =
                new OidcIdToken(
                        "verified-by-framework",
                        java.time.Instant.now(),
                        java.time.Instant.now().plusSeconds(60),
                        Map.of(
                                "iss",
                                "https://provider.invalid/issuer",
                                "sub",
                                subject,
                                "email",
                                subject + "@example.org",
                                "email_verified",
                                true));
        // This test covers mapping after framework verification, not ID-token signature validation.
        // Non-OIDC fixture has no configured issuer and must fail closed instead of accepting an
        // arbitrary issuer.
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> {
                            flow.verified(
                                    a.request(),
                                    new DefaultOidcUser(
                                            Set.of(new SimpleGrantedAuthority("USER")), idToken));
                            a.request().addHeader("Origin", ORIGIN);
                            a.request().addHeader("X-OAuth-CSRF", a.csrf());
                            flow.complete(a.request(), a.response());
                        })
                .isInstanceOf(OAuthException.class);
    }

    @Test
    void oidcMappingPreservesIssuerAndSubjectAfterFrameworkVerification() {
        var a = attempt("LOGIN", null, null, null, "fixture-oidc");
        flow.claim(a.request());
        String subject = UUID.randomUUID().toString();
        var token =
                new OidcIdToken(
                        "verified-by-framework",
                        java.time.Instant.now(),
                        java.time.Instant.now().plusSeconds(60),
                        Map.of(
                                "iss",
                                "https://provider.invalid/issuer",
                                "sub",
                                subject,
                                "email",
                                subject + "@example.org",
                                "email_verified",
                                true));
        flow.verified(
                a.request(),
                new DefaultOidcUser(Set.of(new SimpleGrantedAuthority("USER")), token));
        a.request().addHeader("Origin", ORIGIN);
        a.request().addHeader("X-OAuth-CSRF", a.csrf());
        flow.complete(a.request(), a.response());
        assertThat(
                        externalRepository.findByProviderAndIssuerAndSubject(
                                "fixture-oidc", "https://provider.invalid/issuer", subject))
                .isPresent();
    }

    @Test
    void unknownProviderAndPathTraversalAreRejectedBeforeStart() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> resolver.resolve(new MockHttpServletRequest(), "attacker"))
                .isInstanceOf(OAuthException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> resolver.resolve(new MockHttpServletRequest(), "../fixture"))
                .isInstanceOf(OAuthException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void corruptedPkceVerifierIsRejectedByTokenEndpointFixture() throws Exception {
        var a = attempt();
        UUID id = UUID.fromString(a.request().getCookies()[0].getValue().split("\\.")[0]);
        var properties = new com.livingdocs.identity.config.OAuthProperties();
        properties.setKeyPath(TEST_SECRETS.pepper().toString());
        var codec = new com.livingdocs.identity.security.OAuthContextCodec(properties);
        transactionTemplate.executeWithoutResult(
                status -> {
                    var row = contexts.lockId(id).orElseThrow();
                    var payload = codec.open(id, row.getPayload(), java.util.Map.class);
                    ((java.util.Map<String, Object>) payload.get("attributes"))
                            .put(
                                    "code_verifier",
                                    com.livingdocs.identity.security.OAuthContextCodec.secret());
                    row.transition("PENDING", codec.seal(id, payload));
                });
        long count = identities.count();
        mvc.perform(
                        get("/api/v1/auth/fixture/callback")
                                .secure(true)
                                .param("state", a.request().getParameter("state"))
                                .param("code", "fixture-code")
                                .cookie(a.request().getCookies()))
                .andExpect(status().isBadRequest());
        assertThat(identities.count()).isEqualTo(count);
        assertThat(contexts.findById(id).orElseThrow().getStatus()).isEqualTo("FAILED");
    }

    @Test
    void twoLinkCompletionsOfSameContextAdmitOnlyOneWinner() throws Exception {
        UUID actor = registration.registerLocal(UUID.randomUUID() + "@example.org", PASSWORD);
        var session = sessions.create(actor, 0);
        String proof = flow.reauthenticate(actor, PASSWORD, sessionRequest(session));
        var a = attempt("LINK", actor, proof, session);
        verify(a, UUID.randomUUID().toString());
        attachSession(a, session);
        var other = new MockHttpServletRequest("POST", "/api/v1/auth/oauth/complete");
        other.setCookies(a.request().getCookies());
        other.addHeader("Origin", ORIGIN);
        other.addHeader("X-CSRF-Token", session.csrfToken());
        other.addHeader("X-OAuth-CSRF", a.csrf());
        var gate = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            java.util.function.Function<jakarta.servlet.http.HttpServletRequest, Boolean>
                    operation =
                            req -> {
                                try {
                                    gate.await();
                                    flow.complete(req, new MockHttpServletResponse());
                                    return true;
                                } catch (OAuthException denied) {
                                    return false;
                                } catch (InterruptedException e) {
                                    throw new IllegalStateException(e);
                                }
                            };
            var first = executor.submit(() -> operation.apply(a.request()));
            var second = executor.submit(() -> operation.apply(other));
            gate.countDown();
            assertThat(java.util.List.of(first.get(20, SECONDS), second.get(20, SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        }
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
        Files.writeString(
                path,
                "-----BEGIN "
                        + kind
                        + "-----\n"
                        + Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(bytes)
                        + "\n-----END "
                        + kind
                        + "-----\n",
                StandardCharsets.US_ASCII);
        path.toFile().deleteOnExit();
        return path;
    }

    private record TestSecrets(Path privateKey, Path publicKey, Path pepper) {}

    private UUID fixtureIdentity(String subject) {
        String issuer =
                clientRegistrations
                        .findByRegistrationId("fixture")
                        .getProviderDetails()
                        .getAuthorizationUri();
        return external.login(
                new ExternalPrincipal("fixture", issuer, subject, subject + "@example.org", true));
    }

    @Test
    void existingOAuthIdentityIssuesJwtAndRefreshForAuthenticatedEpoch() throws Exception {
        String subject = UUID.randomUUID().toString();
        UUID identity = fixtureIdentity(subject);
        adminJdbc()
                .update(
                        "update identity.identities set authn_version=7 where identity_id=?",
                        identity);
        var a = attempt();
        verify(a, subject);
        a.request().addHeader("Origin", ORIGIN);
        a.request().addHeader("X-OAuth-CSRF", a.csrf());
        var done = (LoginCompletion) flow.complete(a.request(), a.response());
        assertThat(
                        com.nimbusds.jwt.SignedJWT.parse(done.response().getAccessToken())
                                .getJWTClaimsSet()
                                .getLongClaim("authnVersion"))
                .isEqualTo(7L);
        assertThat(
                        sessions.refresh(done.session().refreshToken(), done.session().csrfToken())
                                .authnVersion())
                .isEqualTo(7L);
    }

    @Test
    void epochChangeAfterCallbackCannotUpgradeOldProviderProof() {
        String subject = UUID.randomUUID().toString();
        UUID identity = fixtureIdentity(subject);
        var a = attempt();
        verify(a, subject);
        // Simulates the epoch boundary of disable/reactivate after provider authentication.
        adminJdbc()
                .update(
                        "update identity.identities set authn_version=authn_version+1 where"
                            + " identity_id=?",
                        identity);
        a.request().addHeader("Origin", ORIGIN);
        a.request().addHeader("X-OAuth-CSRF", a.csrf());
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> flow.complete(a.request(), a.response()))
                .isInstanceOf(SessionException.class);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from identity.refresh_sessions where"
                                    + " identity_id=?",
                                Long.class,
                                identity))
                .isZero();
    }

    @Test
    void staleJwtIsRejectedByOAuthChainBeforeCreatingPasswordProof() throws Exception {
        UUID actor = registration.registerLocal(UUID.randomUUID() + "@example.org", PASSWORD);
        var session = sessions.create(actor, 0);
        String stale = jwtTokens.issue(actor, 0);
        adminJdbc()
                .update(
                        "update identity.identities set authn_version=1 where identity_id=?",
                        actor);
        mvc.perform(
                        MockMvcRequestBuilders.post("/api/v1/auth/oauth/reauthenticate")
                                .secure(true)
                                .header("Origin", ORIGIN)
                                .header("Authorization", "Bearer " + stale)
                                .header("X-CSRF-Token", session.csrfToken())
                                .cookie(
                                        new Cookie("ld_refresh", session.refreshToken()),
                                        new Cookie("ld_csrf", session.csrfToken()))
                                .contentType("application/json")
                                .content("{\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("ACCESS_TOKEN_REVOKED"));
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from identity.oauth_contexts where actor_id=? and"
                                    + " purpose='PROOF'",
                                Long.class,
                                actor))
                .isZero();
    }
}
