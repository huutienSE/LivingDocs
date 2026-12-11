package com.livingdocs.gateway.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.util.matcher.OrServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

import java.util.ArrayList;

/** Anonymous protocol routes; S01 checks state/browser binding and completion Origin/CSRF. */
@Configuration
@ConditionalOnExpression(
        "${livingdocs.security.github-login.enabled:false} ||"
                + " ${livingdocs.security.google-login.enabled:false}")
public class OAuthLoginSecurityConfig {
    @Bean
    @Order(-1)
    SecurityWebFilterChain oauthLoginChain(
            ServerHttpSecurity http,
            UrlBasedCorsConfigurationSource cors,
            @Value("${livingdocs.security.github-login.enabled:false}") boolean githubEnabled,
            @Value("${livingdocs.security.google-login.enabled:false}") boolean googleEnabled) {
        var routes = new ArrayList<ServerWebExchangeMatcher>();
        if (githubEnabled)
            routes.add(
                    ServerWebExchangeMatchers.pathMatchers(
                            HttpMethod.GET,
                            "/api/v1/auth/github/start",
                            "/api/v1/auth/github/callback"));
        if (googleEnabled)
            routes.add(
                    ServerWebExchangeMatchers.pathMatchers(
                            HttpMethod.GET,
                            "/api/v1/auth/google/start",
                            "/api/v1/auth/google/callback"));
        routes.add(
                ServerWebExchangeMatchers.pathMatchers(
                        HttpMethod.POST, "/api/v1/auth/oauth/complete"));
        return http.securityMatcher(new OrServerWebExchangeMatcher(routes))
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .cors(c -> c.configurationSource(cors))
                .authorizeExchange(rules -> rules.anyExchange().permitAll())
                .build();
    }
}
