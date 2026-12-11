package com.livingdocs.identity.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.env.Environment;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * LIV-135: chi khop GET /actuator/prometheus khi request di vao management port rieng
 * (management.server.port khac server.port). Tren business port, request nay roi xuong
 * cac rule con lai cua filter chain va bi tu choi.
 */
public final class ManagementScrapeRequestMatcher implements RequestMatcher {
    private final int managementPort;

    public ManagementScrapeRequestMatcher(Environment environment) {
        int management = environment.getProperty("management.server.port", Integer.class, -1);
        int server = environment.getProperty("server.port", Integer.class, -1);
        this.managementPort = management > 0 && management != server ? management : -1;
    }

    @Override
    public boolean matches(HttpServletRequest request) {
        return managementPort > 0
                && request.getLocalPort() == managementPort
                && "GET".equals(request.getMethod())
                && "/actuator/prometheus".equals(request.getRequestURI());
    }
}
