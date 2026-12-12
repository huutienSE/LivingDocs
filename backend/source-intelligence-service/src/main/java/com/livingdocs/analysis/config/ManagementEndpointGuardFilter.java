package com.livingdocs.analysis.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Enforces the management port boundary for non-health actuator endpoints. */
@Component
public class ManagementEndpointGuardFilter extends OncePerRequestFilter {
    private final Environment environment;

    public ManagementEndpointGuardFilter(Environment environment) {
        this.environment = environment;
    }

    public boolean isManagementPort(HttpServletRequest request) {
        int configured = environment.getProperty("management.server.port", Integer.class, -1);
        int business = environment.getProperty("local.server.port", Integer.class,
                environment.getProperty("server.port", Integer.class, -1));
        int management = configured == 0
                ? environment.getProperty("local.management.port", Integer.class, -1)
                : configured;
        return management > 0 && management != business && request.getLocalPort() == management;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return !uri.startsWith("/actuator/") || uri.equals("/actuator/health") || uri.startsWith("/actuator/health/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (isManagementPort(request)) {
            chain.doFilter(request, response);
            return;
        }
        response.sendError(HttpServletResponse.SC_NOT_FOUND);
    }
}
