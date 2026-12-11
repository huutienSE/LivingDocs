package com.livingdocs.identity.config;

import static org.assertj.core.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.security.oauth2.core.AuthorizationGrantType;

class OAuthClientConfigurationTest {
    @ParameterizedTest
    @ValueSource(strings = {"http://provider.invalid", "https://provider.invalid?x=1",
            "https://provider.invalid#fragment", "https://user@provider.invalid"})
    void invalidAuthorizationResponseIssuerFailsBeforeKeyLoading(String issuer) {
        var p = props();
        p.setCompletionUri("https://localhost:3000/auth/oauth/complete");
        p.getAuthorizationResponseIssuers().put("fixture", issuer);
        assertThatThrownBy(() -> new OAuthClientConfiguration().oauthCodec(p))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("OAuth authorization response issuer requires fixed HTTPS");
    }

    private ClientRegistration registration(String redirect, String token) {
        return ClientRegistration.withRegistrationId("fixture")
                .clientId("fixture")
                .clientSecret("test")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri(redirect)
                .scope("email")
                .authorizationUri("https://provider.invalid/authorize")
                .tokenUri(token)
                .userInfoUri("https://provider.invalid/user")
                .userNameAttributeName("id")
                .build();
    }

    private OAuthProperties props() {
        var p = new OAuthProperties();
        p.setOrigin("https://localhost:3000");
        return p;
    }

    @Test
    void callbackMustExactlyMatchConfiguredOrigin() {
        var resolver =
                new OAuthClientConfiguration()
                        .oauthResolver(
                                new InMemoryClientRegistrationRepository(
                                        registration(
                                                "https://attacker.invalid/api/v1/auth/fixture/callback",
                                                "https://provider.invalid/token")),
                                props());
        assertThatThrownBy(() -> resolver.resolve(new MockHttpServletRequest(), "fixture"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void insecureTokenEndpointIsRejected() {
        var resolver =
                new OAuthClientConfiguration()
                        .oauthResolver(
                                new InMemoryClientRegistrationRepository(
                                        registration(
                                                "https://localhost:3000/api/v1/auth/fixture/callback",
                                                "http://provider.invalid/token")),
                                props());
        assertThatThrownBy(() -> resolver.resolve(new MockHttpServletRequest(), "fixture"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void hostHeadersCannotRewriteRedirect() {
        var resolver =
                new OAuthClientConfiguration()
                        .oauthResolver(
                                new InMemoryClientRegistrationRepository(
                                        registration(
                                                "https://localhost:3000/api/v1/auth/fixture/callback",
                                                "https://provider.invalid/token")),
                                props());
        var req = new MockHttpServletRequest();
        req.addHeader("Host", "attacker.invalid");
        req.addHeader("X-Forwarded-Host", "attacker.invalid");
        assertThat(resolver.resolve(req, "fixture").getRedirectUri())
                .isEqualTo("https://localhost:3000/api/v1/auth/fixture/callback");
    }
}
