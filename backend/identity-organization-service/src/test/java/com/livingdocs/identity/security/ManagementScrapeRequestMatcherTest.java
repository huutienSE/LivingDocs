package com.livingdocs.identity.security;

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
                .withProperty("server.port", "8081").withProperty("management.server.port", "9092"));
        assertThat(matcher.matches(get("/actuator/prometheus", 9092))).isTrue();
        assertThat(matcher.matches(get("/actuator/prometheus", 8081))).isFalse();
        assertThat(matcher.matches(get("/actuator/env", 9092))).isFalse();
        MockHttpServletRequest post = get("/actuator/prometheus", 9092);
        post.setMethod("POST");
        assertThat(matcher.matches(post)).isFalse();
    }

    @Test
    void neverMatchesWhenManagementSharesBusinessPort() {
        var unset = new ManagementScrapeRequestMatcher(new MockEnvironment().withProperty("server.port", "8081"));
        var same = new ManagementScrapeRequestMatcher(new MockEnvironment()
                .withProperty("server.port", "8081").withProperty("management.server.port", "8081"));
        assertThat(unset.matches(get("/actuator/prometheus", 8081))).isFalse();
        assertThat(same.matches(get("/actuator/prometheus", 8081))).isFalse();
    }
}
