package com.livingdocs.gateway.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.util.matcher.OrServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

/** Anonymous protocol routes; S01 checks state/browser binding and completion Origin/CSRF. */
@Configuration
@ConditionalOnProperty(name = "livingdocs.security.github-login.enabled", havingValue = "true")
public class GitHubLoginSecurityConfig {
    @Bean
    @Order(-1)
    SecurityWebFilterChain githubLoginChain(
            ServerHttpSecurity http, UrlBasedCorsConfigurationSource cors) {
        return http.securityMatcher(
                        new OrServerWebExchangeMatcher(
                                ServerWebExchangeMatchers.pathMatchers(
                                        HttpMethod.GET,
                                        "/api/v1/auth/github/start",
                                        "/api/v1/auth/github/callback"),
                                ServerWebExchangeMatchers.pathMatchers(
                                        HttpMethod.POST, "/api/v1/auth/oauth/complete")))
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .cors(c -> c.configurationSource(cors))
                .authorizeExchange(rules -> rules.anyExchange().permitAll())
                .build();
    }
}
