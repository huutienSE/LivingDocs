package com.livingdocs.identity.security;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * LIV-135 Business Flow: dem ket qua login (API-001) va refresh (API-004) theo HTTP status cuoi cung.
 * Khong doi logic xac thuc; chi quan sat. Nhan la tap dong: flow x outcome, khong co email/userId.
 */
@Component
public class AuthFlowMetricsFilter extends OncePerRequestFilter {
    static final String METRIC = "livingdocs.auth.requests";
    private static final String LOGIN = "/api/v1/auth/login";
    private static final String REFRESH = "/api/v1/auth/refresh";

    private final MeterRegistry registry;

    private static final String[] OUTCOMES = {"success", "invalid_credentials", "session_invalid", "forbidden",
            "rate_limited", "bad_request", "unavailable", "error", "other_client_error"};

    public AuthFlowMetricsFilter(MeterRegistry registry) {
        this.registry = registry;
        // Dang ky san series = 0 de increase()/rate() tinh ca lan login dau tien sau khi khoi dong.
        for (String flow : new String[] {"login", "refresh"}) {
            for (String outcome : OUTCOMES) {
                if (!("login".equals(flow) && "session_invalid".equals(outcome))
                        && !("refresh".equals(flow) && "invalid_credentials".equals(outcome))) {
                    counter(flow, outcome);
                }
            }
        }
    }

    private Counter counter(String flow, String outcome) {
        return Counter.builder(METRIC)
                .description("Login and refresh results by outcome")
                .tag("flow", flow)
                .tag("outcome", outcome)
                .register(registry);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return !"POST".equals(request.getMethod()) || !(LOGIN.equals(uri) || REFRESH.equals(uri));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String flow = LOGIN.equals(request.getRequestURI()) ? "login" : "refresh";
        boolean failed = true;
        try {
            chain.doFilter(request, response);
            failed = false;
        } finally {
            int status = failed && response.getStatus() < 400 ? 500 : response.getStatus();
            counter(flow, outcome(flow, status)).increment();
        }
    }

    static String outcome(String flow, int status) {
        if (status >= 200 && status < 300) return "success";
        if (status == 401) return "login".equals(flow) ? "invalid_credentials" : "session_invalid";
        if (status == 403) return "forbidden";
        if (status == 429) return "rate_limited";
        if (status == 400 || status == 415) return "bad_request";
        if (status == 503) return "unavailable";
        return status >= 500 ? "error" : "other_client_error";
    }
}
