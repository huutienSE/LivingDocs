package com.livingdocs.analysis.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.livingdocs.analysis.config.ManagementEndpointGuardFilter;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.server.port=0")
@AutoConfigureMetrics
@ActiveProfiles("db")
@Testcontainers
class S03ManagementEndpointIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("livingdocs")
            .withUsername("postgres")
            .withPassword("postgres")
            .withInitScript("s03-test-schema.sql");

    @DynamicPropertySource
    static void configureDatabase(DynamicPropertyRegistry registry) {
        registry.add("DB_URL", POSTGRES::getJdbcUrl);
        registry.add("DB_SCHEMA", () -> "intelligence");
        registry.add("DB_USERNAME", () -> "ld_s03_app");
        registry.add("DB_PASSWORD", () -> "test_app_password");
        registry.add("FLYWAY_USERNAME", POSTGRES::getUsername);
        registry.add("FLYWAY_PASSWORD", POSTGRES::getPassword);
    }

    @LocalServerPort
    int businessPort;

    @LocalManagementPort
    int managementPort;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void servesPrometheusOnlyThroughManagementGet() throws Exception {
        assertThat(managementPort).isNotEqualTo(businessPort);
        var metrics = request(managementPort, "GET", "/actuator/prometheus");
        assertThat(metrics.statusCode()).isEqualTo(200);
        assertThat(metrics.body()).contains("jvm_memory_used_bytes", "application=\"source-intelligence-service\"");

        assertThat(request(businessPort, "GET", "/actuator/prometheus").statusCode()).isIn(401, 403, 404);
        assertThat(request(managementPort, "POST", "/actuator/prometheus").statusCode()).isIn(401, 403, 404, 405);
        assertThat(request(managementPort, "GET", "/actuator/prometheus/extra").statusCode()).isIn(401, 403, 404);
        assertThat(request(managementPort, "GET", "/actuator/env").statusCode()).isIn(401, 403, 404);
    }

    @Test
    void keepsBusinessReadsAuthenticated() throws Exception {
        String path = "/api/v1/analysis-jobs/50e2198b-41af-4ae2-869f-9037d72c4933";
        assertThat(request(businessPort, "GET", path).statusCode()).isEqualTo(401);
        assertThat(request(managementPort, "GET", path).statusCode()).isIn(401, 403, 404);
    }

    @Test
    void sharedManagementAndBusinessPortIsNotAManagementBoundary() {
        var environment = new MockEnvironment()
                .withProperty("server.port", "8083")
                .withProperty("management.server.port", "8083");
        var request = new MockHttpServletRequest("GET", "/actuator/prometheus");
        request.setLocalPort(8083);

        assertThat(new ManagementEndpointGuardFilter(environment).isManagementPort(request)).isFalse();
    }

    private HttpResponse<String> request(int port, String method, String path)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .method(method, HttpRequest.BodyPublishers.noBody())
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
