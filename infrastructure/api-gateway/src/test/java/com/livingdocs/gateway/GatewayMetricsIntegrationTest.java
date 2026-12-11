package com.livingdocs.gateway;

import java.net.ServerSocket;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * LIV-135 Phase A: Prometheus scrape chi mo tren management port, metric route/status/latency
 * duoc ghi nhan, va nhan metric khong chua ID thuc (tenantId, workspaceId...).
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "JWT_ISSUER_URI=https://issuer.example.test",
                "JWT_AUDIENCE=livingdocs-api",
                "management.server.port=0"
        }
)
@AutoConfigureWebTestClient
class GatewayMetricsIntegrationTest {

    private static final DisposableServer S01 = HttpServer.create()
            .host("127.0.0.1")
            .port(0)
            .handle((request, response) -> response
                    .header("Content-Type", "application/json")
                    .sendString(Mono.just("{}")))
            .bindNow();

    private static final int CLOSED_PORT = closedPort();

    @DynamicPropertySource
    static void configureDownstreamUris(DynamicPropertyRegistry registry) {
        registry.add("S01_SERVICE_URI", () -> "http://127.0.0.1:" + S01.port());
        // S04 khong chay: Gateway phai tra loi 5xx va metric phai ghi nhan duoc.
        registry.add("S04_SERVICE_URI", () -> "http://127.0.0.1:" + CLOSED_PORT);
    }

    private static int closedPort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stopStub() {
        S01.disposeNow();
    }

    @Autowired
    WebTestClient client;

    @LocalManagementPort
    int managementPort;

    @MockitoBean
    ReactiveJwtDecoder jwtDecoder;

    @BeforeEach
    void configureJwt() {
        Instant now = Instant.now();
        Jwt jwt = Jwt.withTokenValue("metrics-token")
                .header("alg", "RS256")
                .subject("test-user")
                .issuedAt(now)
                .expiresAt(now.plusSeconds(300))
                .claim("iss", "https://issuer.example.test")
                .claim("aud", java.util.List.of("livingdocs-api"))
                .build();
        when(jwtDecoder.decode("metrics-token")).thenReturn(Mono.just(jwt));
    }

    private WebTestClient management() {
        return WebTestClient.bindToServer()
                .baseUrl("http://127.0.0.1:" + managementPort)
                .build();
    }

    private String scrape() {
        return management().get().uri("/actuator/prometheus")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
    }

    @Test
    void prometheusIsServedOnManagementPortOnly() {
        assertThat(scrape()).contains("jvm_memory_used_bytes").contains("application=\"api-gateway\"");

        client.get().uri("/actuator/prometheus")
                .header(HttpHeaders.AUTHORIZATION, "Bearer metrics-token")
                .exchange()
                .expectStatus().isForbidden();
    }

    @Test
    void routedRequestIsRecordedByRouteIdWithHistogram() {
        client.get().uri("/api/v1/users/me/access-context")
                .header(HttpHeaders.AUTHORIZATION, "Bearer metrics-token")
                .exchange()
                .expectStatus().isOk();

        String body = scrape();
        assertThat(body)
                .contains("spring_cloud_gateway_requests_seconds_count")
                .contains("routeId=\"s01-get-api-038-038\"")
                .contains("spring_cloud_gateway_requests_seconds_bucket");
    }

    @Test
    void rejectedAndFailedRequestsAreVisibleWithoutIdLabels() {
        String tenantId = UUID.randomUUID().toString();
        String workspaceId = UUID.randomUUID().toString();

        // 401: bi Spring Security chan truoc khi vao route
        client.get().uri("/api/v1/users/me/access-context")
                .exchange()
                .expectStatus().isUnauthorized();

        // 503 UPSTREAM_UNAVAILABLE: route ton tai nhung S04 khong chay
        client.get().uri("/api/v1/approval-queue")
                .header(HttpHeaders.AUTHORIZATION, "Bearer metrics-token")
                .exchange()
                .expectStatus().is5xxServerError();

        // Path co ID thuc: nhan metric khong duoc chua cac ID nay
        client.get().uri("/api/v1/tenants/" + tenantId + "/workspaces/" + workspaceId + "/repository-grants")
                .header(HttpHeaders.AUTHORIZATION, "Bearer metrics-token")
                .exchange()
                .expectStatus().isOk();

        String body = scrape();
        assertThat(body).contains("status=\"401\"");
        assertThat(body).containsPattern("spring_cloud_gateway_requests_seconds_count\\{[^}]*httpStatusCode=\"503\"[^}]*outcome=\"SERVER_ERROR\"[^}]*routeId=\"s04-");
        assertThat(body).doesNotContain(tenantId).doesNotContain(workspaceId);
    }
}
