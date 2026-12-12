package com.livingdocs.gateway.filter;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/** Scoped response policy for the six LIV-151 operations, including security failures. */
public final class GitHubAuthorizationGatewayPolicy {
    private GitHubAuthorizationGatewayPolicy() {}
    public static boolean applies(ServerWebExchange exchange) {
        return exchange.getRequest().getPath().value().startsWith("/api/v1/integrations/github/");
    }
    public static Mono<Void> problem(ServerWebExchange exchange, HttpStatus status, String code) {
        return GatewayProblems.problem(exchange, status, code, "GitHub authorization request could not be completed");
    }
}
