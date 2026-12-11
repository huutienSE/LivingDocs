package com.livingdocs.identity;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import com.livingdocs.identity.service.impl.GitHubOAuthUserServiceImpl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.core.endpoint.DefaultMapOAuth2AccessTokenResponseConverter;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

class GitHubOAuthUserServiceTest {
    private MockRestServiceServer server;
    private GitHubOAuthUserServiceImpl users;

    @BeforeEach
    void configure() {
        var builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        users = new GitHubOAuthUserServiceImpl(builder.build());
    }

    private OAuth2UserRequest request(Set<String> scopes) {
        var registration =
                ClientRegistration.withRegistrationId("github")
                        .clientId("test-client")
                        .clientSecret("test-only-secret")
                        .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                        .redirectUri("https://localhost:3000/api/v1/auth/github/callback")
                        .authorizationUri("https://github.com/login/oauth/authorize")
                        .tokenUri("https://github.com/login/oauth/access_token")
                        .userInfoUri("https://api.github.com/user")
                        .userNameAttributeName("id")
                        .build();
        return new OAuth2UserRequest(
                registration,
                new OAuth2AccessToken(
                        OAuth2AccessToken.TokenType.BEARER,
                        "test-only-provider-token",
                        Instant.now(),
                        Instant.now().plusSeconds(60),
                        scopes));
    }

    private void profile(String body) {
        server.expect(requestTo("https://api.github.com/user"))
                .andExpect(header("Authorization", "Bearer test-only-provider-token"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    }

    private void emails(String body) {
        server.expect(requestTo("https://api.github.com/user/emails?per_page=100&page=1"))
                .andExpect(header("Authorization", "Bearer test-only-provider-token"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    }

    private org.springframework.security.oauth2.core.user.OAuth2User load() {
        return users.loadUser(request(Set.of("read:user", "user:email")));
    }

    @Test
    void usesImmutableIdAndVerifiedPrimaryEvenWhenPublicEmailIsMissing() {
        profile("{\"id\":123456789,\"login\":\"renamed-user\",\"email\":null}");
        emails(
                "[{\"email\":\"secondary@example.org\",\"primary\":false,\"verified\":true},{\"email\":\"primary@example.org\",\"primary\":true,\"verified\":true}]");
        var result = load();
        assertThat(result.getName()).isEqualTo("123456789");
        assertThat((String) result.getAttribute("email")).isEqualTo("primary@example.org");
        assertThat((Boolean) result.getAttribute("email_verified")).isTrue();
        assertThat(result.getAttributes()).doesNotContainKey("access_token");
        server.verify();
    }

    @Test
    void doesNotSubstituteVerifiedSecondaryOrUnverifiedPublicEmail() {
        profile("{\"id\":123,\"email\":\"untrusted@example.org\"}");
        emails(
                "[{\"email\":\"secondary@example.org\",\"primary\":false,\"verified\":true},{\"email\":\"primary@example.org\",\"primary\":true,\"verified\":false}]");
        var result = load();
        assertThat((Boolean) result.getAttribute("email_verified")).isFalse();
        assertThat(result.getAttributes()).doesNotContainKey("email");
        server.verify();
    }

    @Test
    void emptyEmailsStillReturnSubjectForExistingIdentityLookup() {
        profile("{\"id\":123}");
        emails("[]");
        assertThat(load().getName()).isEqualTo("123");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "0", "-1", "1.5", "\"username\"", "\"123\""})
    void rejectsMissingOrInvalidNumericId(String id) {
        profile("{\"id\":" + id + "}");
        assertThatThrownBy(this::load)
                .isInstanceOf(OAuth2AuthenticationException.class)
                .satisfies(
                        ex ->
                                assertThat(
                                                ((OAuth2AuthenticationException) ex)
                                                        .getError()
                                                        .getErrorCode())
                                        .isEqualTo("OAUTH_PROVIDER_PROFILE_INVALID"));
        server.verify();
    }

    @Test
    void rejectsReducedConsentBeforeCallingProvider() {
        assertThatThrownBy(() -> users.loadUser(request(Set.of("read:user"))))
                .isInstanceOf(OAuth2AuthenticationException.class);
        server.verify();
    }

    @Test
    void acceptsCommaDelimitedScopesFromGitHubTokenResponse() {
        profile("{\"id\":123}");
        emails("[]");
        var token = new DefaultMapOAuth2AccessTokenResponseConverter().convert(
                Map.of("access_token", "test-only-provider-token", "token_type", "bearer",
                        "scope", "read:user,user:email")).getAccessToken();
        var registration = request(Set.of()).getClientRegistration();
        assertThat(users.loadUser(new OAuth2UserRequest(registration, token)).getName())
                .isEqualTo("123");
        server.verify();
    }

    @Test
    void commaDelimitedScopesStillRequireEmailPermission() {
        var token = new DefaultMapOAuth2AccessTokenResponseConverter().convert(
                Map.of("access_token", "test-only-provider-token", "token_type", "bearer",
                        "scope", "read:user,repo")).getAccessToken();
        var registration = request(Set.of()).getClientRegistration();
        assertThatThrownBy(() -> users.loadUser(new OAuth2UserRequest(registration, token)))
                .isInstanceOf(OAuth2AuthenticationException.class)
                .satisfies(error -> assertThat(((OAuth2AuthenticationException) error).getError()
                        .getErrorCode()).isEqualTo("OAUTH_PROVIDER_SCOPE_MISSING"));
        server.verify();
    }

    @Test
    void acceptsGitHubNormalizedUserScope() {
        profile("{\"id\":123}");
        emails("[]");
        assertThat(users.loadUser(request(Set.of("user"))).getName()).isEqualTo("123");
        server.verify();
    }

    @Test
    void discardsProviderResponseBodiesAndExceptionCause() {
        profile("{\"id\":123}");
        server.expect(requestTo("https://api.github.com/user/emails?per_page=100&page=1"))
                .andRespond(
                        withStatus(HttpStatus.FORBIDDEN)
                                .body("sensitive-body test-only-provider-token"));
        assertThatThrownBy(this::load)
                .isInstanceOf(OAuth2AuthenticationException.class)
                .hasMessage("GitHub identity could not be verified")
                .hasNoCause();
        server.verify();
    }

    @Test
    void failsClosedOnProviderOutage() {
        server.expect(requestTo("https://api.github.com/user")).andRespond(withServerError());
        assertThatThrownBy(this::load)
                .isInstanceOf(OAuth2AuthenticationException.class)
                .satisfies(
                        ex ->
                                assertThat(
                                                ((OAuth2AuthenticationException) ex)
                                                        .getError()
                                                        .getErrorCode())
                                        .isEqualTo("OAUTH_PROVIDER_UNAVAILABLE"));
        server.verify();
    }

    @Test
    void readsNextEmailPageWhenPrimaryIsNotOnFirstPage() {
        profile("{\"id\":123}");
        String secondary =
                "{\"email\":\"secondary@example.org\",\"primary\":false,\"verified\":true}";
        emails("[" + String.join(",", java.util.Collections.nCopies(100, secondary)) + "]");
        server.expect(requestTo("https://api.github.com/user/emails?per_page=100&page=2"))
                .andRespond(
                        withSuccess(
                                "[{\"email\":\"primary@example.org\",\"primary\":true,\"verified\":true}]",
                                MediaType.APPLICATION_JSON));
        assertThat((String) load().getAttribute("email")).isEqualTo("primary@example.org");
        server.verify();
    }
}
