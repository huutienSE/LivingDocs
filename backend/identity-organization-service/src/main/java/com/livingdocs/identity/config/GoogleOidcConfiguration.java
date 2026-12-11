package com.livingdocs.identity.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "livingdocs.security.oauth.google.enabled", havingValue = "true")
public class GoogleOidcConfiguration {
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
