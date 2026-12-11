package com.livingdocs.gateway.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers;

/** Opt-in anonymous ingress for GitHub HMAC webhooks (API-068). S02 enforces raw-body HMAC. */
@Configuration
@ConditionalOnProperty(name = "livingdocs.security.github-webhook.enabled", havingValue = "true")
public class GitHubWebhookSecurityConfig {
    @Bean
    @Order(-1)
    SecurityWebFilterChain githubWebhookChain(ServerHttpSecurity http) {
        return http.securityMatcher(
                        ServerWebExchangeMatchers.pathMatchers(
                                HttpMethod.POST, "/integrations/github/webhooks"))
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .authorizeExchange(rules -> rules.anyExchange().permitAll())
                .build();
    }
}
