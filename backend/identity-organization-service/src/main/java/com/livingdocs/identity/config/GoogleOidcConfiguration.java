package com.livingdocs.identity.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientProperties;
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientPropertiesMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;

import java.util.List;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "livingdocs.security.oauth.google.enabled", havingValue = "true")
@EnableConfigurationProperties(OAuth2ClientProperties.class)
public class GoogleOidcConfiguration {
    private static final String GOOGLE_ISSUER = "https://accounts.google.com";

    @Bean
    ClientRegistrationRepository oauthClientRegistrations(OAuth2ClientProperties properties) {
        var registrations = new OAuth2ClientPropertiesMapper(properties).asClientRegistrations();
        var google = registrations.get("google");
        if (google == null) {
            throw new IllegalStateException("Google OIDC requires a client registration");
        }
        // The profile provides fixed endpoints. Attach the issuer after Boot maps the
        // registrations so Spring still verifies ID tokens without startup discovery.
        registrations.put(
                "google",
                ClientRegistration.withClientRegistration(google).issuerUri(GOOGLE_ISSUER).build());
        return new InMemoryClientRegistrationRepository(List.copyOf(registrations.values()));
    }

    @Bean
    OidcUserService oidcUserService() {
        var users = new OidcUserService();
        // Google supplies sub/email/email_verified in the validated ID token for openid email.
        // Avoid an unnecessary UserInfo round trip; signature/issuer/audience/nonce validation
        // still occurs in Spring's OIDC authentication provider before this service is called.
        users.setRetrieveUserInfo(
                request -> !"google".equals(request.getClientRegistration().getRegistrationId()));
        return users;
    }
}
