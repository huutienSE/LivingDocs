package com.livingdocs.analysis.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * LIV-135: S03 chua co Spring Security. Filter nay giu /actuator/prometheus chi tra loi tren
 * management port rieng; tren business port moi /actuator/** ngoai health deu tra 404.
 */
@Component
public class ManagementEndpointGuardFilter extends OncePerRequestFilter {
    private final int managementPort;

    public ManagementEndpointGuardFilter(Environment environment) {
        int management = environment.getProperty("management.server.port", Integer.class, -1);
        int server = environment.getProperty("server.port", Integer.class, -1);
        this.managementPort = management > 0 && management != server ? management : -1;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return !uri.startsWith("/actuator/") || uri.equals("/actuator/health") || uri.startsWith("/actuator/health/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (managementPort > 0 && request.getLocalPort() == managementPort) {
            chain.doFilter(request, response);
            return;
        }
        response.sendError(HttpServletResponse.SC_NOT_FOUND);
    }
}
