package com.livingdocs.config;

import com.livingdocs.exception.RepositoryConnectionProblems;
import com.livingdocs.model.RepositoryConnectionError;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/** Security filter chain for API-068 HMAC webhook ingress when enabled. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "livingdocs.webhook.admission.enabled", havingValue = "true")
@EnableConfigurationProperties(WebhookDeliveryProperties.class)
public class WebhookSecurityConfiguration {
    @Bean
    @Order(-2)
    SecurityFilterChain webhookSecurityFilterChain(HttpSecurity http, RepositoryConnectionProblems problems)
            throws Exception {
        return http.securityMatcher("/integrations/github/webhooks", "/integrations/github/webhooks/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/integrations/github/webhooks").permitAll()
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, ex) ->
                                problems.write(RepositoryConnectionError.METHOD_NOT_ALLOWED, request, response))
                        .accessDeniedHandler((request, response, ex) ->
                                problems.write(RepositoryConnectionError.METHOD_NOT_ALLOWED, request, response)))
                .build();
    }
}
