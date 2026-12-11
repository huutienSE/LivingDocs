package com.livingdocs.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

class ManagementScrapeRequestMatcherTest {
    private static MockHttpServletRequest get(String uri, int localPort) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.setLocalPort(localPort);
        return request;
    }

    @Test
    void matchesScrapeOnlyOnSeparateManagementPort() {
        var matcher = new ManagementScrapeRequestMatcher(new MockEnvironment()
                .withProperty("server.port", "8082").withProperty("management.server.port", "9093"));
        assertThat(matcher.matches(get("/actuator/prometheus", 9093))).isTrue();
        assertThat(matcher.matches(get("/actuator/prometheus", 8082))).isFalse();
        assertThat(matcher.matches(get("/actuator/env", 9093))).isFalse();
        MockHttpServletRequest post = get("/actuator/prometheus", 9093);
        post.setMethod("POST");
        assertThat(matcher.matches(post)).isFalse();
    }

    @Test
    void neverMatchesWhenManagementSharesBusinessPort() {
        var unset = new ManagementScrapeRequestMatcher(new MockEnvironment().withProperty("server.port", "8082"));
        var same = new ManagementScrapeRequestMatcher(new MockEnvironment()
                .withProperty("server.port", "8082").withProperty("management.server.port", "8082"));
        assertThat(unset.matches(get("/actuator/prometheus", 8082))).isFalse();
        assertThat(same.matches(get("/actuator/prometheus", 8082))).isFalse();
    }
}
