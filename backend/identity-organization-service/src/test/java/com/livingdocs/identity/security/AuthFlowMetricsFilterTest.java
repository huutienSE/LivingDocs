package com.livingdocs.identity.security;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuthFlowMetricsFilterTest {
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AuthFlowMetricsFilter filter = new AuthFlowMetricsFilter(registry);

    private void call(String method, String uri, int status) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> ((HttpServletResponse) res).setStatus(status));
    }

    private double count(String flow, String outcome) {
        var counter = registry.find(AuthFlowMetricsFilter.METRIC).tag("flow", flow).tag("outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void countsLoginAndRefreshByOutcome() throws Exception {
        call("POST", "/api/v1/auth/login", 200);
        call("POST", "/api/v1/auth/login", 401);
        call("POST", "/api/v1/auth/login", 429);
        call("POST", "/api/v1/auth/refresh", 200);
        call("POST", "/api/v1/auth/refresh", 401);
        call("POST", "/api/v1/auth/refresh", 403);

        assertThat(count("login", "success")).isEqualTo(1);
        assertThat(count("login", "invalid_credentials")).isEqualTo(1);
        assertThat(count("login", "rate_limited")).isEqualTo(1);
        assertThat(count("refresh", "success")).isEqualTo(1);
        assertThat(count("refresh", "session_invalid")).isEqualTo(1);
        assertThat(count("refresh", "forbidden")).isEqualTo(1);
    }

    @Test
    void preRegistersZeroSeriesSoTheFirstLoginIsVisible() {
        assertThat(count("login", "success")).isZero();
        assertThat(registry.find(AuthFlowMetricsFilter.METRIC).tag("flow", "login").tag("outcome", "success").counter()).isNotNull();
        assertThat(registry.find(AuthFlowMetricsFilter.METRIC).tag("flow", "refresh").tag("outcome", "session_invalid").counter()).isNotNull();
    }

    @Test
    void ignoresOtherRequests() throws Exception {
        call("GET", "/api/v1/auth/login", 405);
        call("POST", "/api/v1/auth/register", 201);
        assertThat(registry.find(AuthFlowMetricsFilter.METRIC).counters())
                .isNotEmpty()
                .allSatisfy(counter -> assertThat(counter.count()).isZero());
    }

    @Test
    void unhandledExceptionCountsAsError() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        assertThatThrownBy(() -> filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(count("login", "error")).isEqualTo(1);
    }
}
