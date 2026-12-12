package com.livingdocs.analysis.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class ManagementEndpointGuardFilterTest {
    private final ManagementEndpointGuardFilter filter = new ManagementEndpointGuardFilter(new MockEnvironment()
            .withProperty("server.port", "8083").withProperty("management.server.port", "9094"));

    private MockHttpServletResponse call(String uri, int localPort) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.setLocalPort(localPort);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        if (chain.getRequest() != null) response.setStatus(200);
        return response;
    }

    @Test
    void scrapeOnlyOnManagementPort() throws Exception {
        assertThat(call("/actuator/prometheus", 9094).getStatus()).isEqualTo(200);
        assertThat(call("/actuator/prometheus", 8083).getStatus()).isEqualTo(404);
        assertThat(call("/actuator/env", 8083).getStatus()).isEqualTo(404);
    }

    @Test
    void healthAndBusinessPathsAreUntouched() throws Exception {
        assertThat(call("/actuator/health", 8083).getStatus()).isEqualTo(200);
        assertThat(call("/actuator/health/readiness", 8083).getStatus()).isEqualTo(200);
        assertThat(call("/api/v1/anything", 8083).getStatus()).isEqualTo(200);
    }

    @Test
    void withoutSeparatePortScrapeIsHidden() throws Exception {
        var shared = new ManagementEndpointGuardFilter(new MockEnvironment().withProperty("server.port", "8083"));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/prometheus");
        request.setLocalPort(8083);
        MockHttpServletResponse response = new MockHttpServletResponse();
        shared.doFilter(request, response, new MockFilterChain());
        assertThat(response.getStatus()).isEqualTo(404);
    }
}
