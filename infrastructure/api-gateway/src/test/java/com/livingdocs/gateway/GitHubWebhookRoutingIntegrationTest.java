package com.livingdocs.gateway;

import static org.mockito.Mockito.when;

import java.time.Instant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

class GitHubWebhookRoutingIntegrationTest {

    @Nested
    @SpringBootTest(
            webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
            properties = {
                    "JWT_ISSUER_URI=https://issuer.example.test",
                    "JWT_AUDIENCE=livingdocs-api",
                    "management.server.port=0",
                    "GATEWAY_GITHUB_WEBHOOK_ENABLED=true"
            })
    @AutoConfigureWebTestClient
    class EnabledWebhookRouteTests {
        private static final DisposableServer S02 = HttpServer.create()
                .host("127.0.0.1")
                .port(0)
                .handle((request, response) -> request.receive().aggregate().asString()
                        .defaultIfEmpty("")
                        .flatMap(body -> response
                                .status(202)
                                .header("Content-Type", "application/json")
                                .sendString(Mono.just(
                                        request.method().name()
                                                + "|" + request.uri()
                                                + "|" + request.requestHeaders().get("X-Hub-Signature-256")
                                                + "|" + request.requestHeaders().get("X-GitHub-Event")
                                                + "|" + request.requestHeaders().get("X-GitHub-Delivery")
                                                + "|" + request.requestHeaders().get("X-Tenant-Id")
                                                + "|" + body))
                                .then()))
                .bindNow();

        @DynamicPropertySource
        static void properties(DynamicPropertyRegistry registry) {
            registry.add("S02_SERVICE_URI", () -> "http://127.0.0.1:" + S02.port());
        }

        @Autowired private WebTestClient client;
        @MockitoBean private ReactiveJwtDecoder decoder;

        @BeforeEach
        void jwt() {
            when(decoder.decode("test-jwt")).thenReturn(Mono.just(
                    Jwt.withTokenValue("test-jwt")
                            .header("alg", "RS256")
                            .subject("00000000-0000-0000-0000-000000000124")
                            .issuedAt(Instant.now())
                            .expiresAt(Instant.now().plusSeconds(60))
                            .build()));
        }

        @AfterAll
        static void close() {
            S02.disposeNow();
        }

        @Test
        void forwardsAnonymousWebhookWithExactRawBodyAndStripsSpoofedHeaders() {
            String rawBody = "{\"installation\":{\"id\":42},\"repository\":{\"id\":51}} ";
            client.post()
                    .uri("/integrations/github/webhooks")
                    .header("Content-Type", "application/json")
                    .header("X-Hub-Signature-256", "sha256=abc")
                    .header("X-GitHub-Event", "push")
                    .header("X-GitHub-Delivery", "11111111-1111-4111-8111-111111111111")
                    .header("X-Tenant-Id", "spoofed-tenant")
                    .bodyValue(rawBody)
                    .exchange()
                    .expectStatus().isAccepted()
                    .expectBody(String.class)
                    .isEqualTo("POST|/integrations/github/webhooks|sha256=abc|push|11111111-1111-4111-8111-111111111111|null|" + rawBody);
        }

        @Test
        void rejectsGetOnWebhookPathWhenEnabled() {
            client.get()
                    .uri("/integrations/github/webhooks")
                    .exchange()
                    .expectStatus().isUnauthorized();
        }
    }

    @Nested
    @SpringBootTest(
            webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
            properties = {
                    "JWT_ISSUER_URI=https://issuer.example.test",
                    "JWT_AUDIENCE=livingdocs-api",
                    "management.server.port=0",
                    "GATEWAY_GITHUB_WEBHOOK_ENABLED=false"
            })
    @AutoConfigureWebTestClient
    class DisabledWebhookRouteTests {
        @Autowired private WebTestClient client;
        @MockitoBean private ReactiveJwtDecoder decoder;

        @Test
        void rejectsAnonymousWebhookWhenDisabled() {
            client.post()
                    .uri("/integrations/github/webhooks")
                    .header("Content-Type", "application/json")
                    .bodyValue("{}")
                    .exchange()
                    .expectStatus().isUnauthorized();
        }
    }
}
