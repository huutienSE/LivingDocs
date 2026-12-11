package com.livingdocs.gateway;

import static org.mockito.Mockito.when;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

import java.time.Instant;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "JWT_ISSUER_URI=https://issuer.example.test",
            "JWT_AUDIENCE=livingdocs-api",
            "management.server.port=0",
            "GATEWAY_GITHUB_LOGIN_ENABLED=true",
            "GATEWAY_GOOGLE_LOGIN_ENABLED=false",
            "GATEWAY_ALLOWED_ORIGINS=https://localhost:3000"
        })
@AutoConfigureWebTestClient
class GitHubLoginRoutingIntegrationTest {
    private static final DisposableServer S01 =
            HttpServer.create()
                    .host("127.0.0.1")
                    .port(0)
                    .handle(
                            (request, response) -> {
                                if (request.uri().startsWith("/api/v1/auth/github/callback")) {
                                    return response.status(303)
                                            .header(
                                                    "Location",
                                                    "https://localhost:3000/auth/oauth/complete")
                                            .header("Cache-Control", "no-store")
                                            .send();
                                }
                                return response.header("Content-Type", "text/plain")
                                        .sendString(
                                                Mono.just(
                                                        request.method().name()
                                                                + "|"
                                                                + request.uri()
                                                                + "|"
                                                                + request.requestHeaders()
                                                                        .get("Cookie")
                                                                + "|"
                                                                + request.requestHeaders()
                                                                        .get("X-OAuth-CSRF")));
                            })
                    .bindNow();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry p) {
        p.add("S01_SERVICE_URI", () -> "http://127.0.0.1:" + S01.port());
    }

    @Autowired WebTestClient client;
    @MockitoBean ReactiveJwtDecoder decoder;

    @BeforeEach
    void jwt() {
        when(decoder.decode("test-jwt"))
                .thenReturn(
                        Mono.just(
                                Jwt.withTokenValue("test-jwt")
                                        .header("alg", "RS256")
                                        .subject("00000000-0000-0000-0000-000000000140")
                                        .issuedAt(Instant.now())
                                        .expiresAt(Instant.now().plusSeconds(60))
                                        .build()));
    }

    @AfterAll
    static void close() {
        S01.disposeNow();
    }

    @Test
    void anonymousStartIsRoutedExactly() {
        client.get()
                .uri("/api/v1/auth/github/start")
                .header("Origin", "https://localhost:3000")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .isEqualTo("GET|/api/v1/auth/github/start|null|null");
    }

    @Test
    void anonymousCallbackPreservesFixedRedirect() {
        client.get()
                .uri("/api/v1/auth/github/callback?state=test&code=fixture")
                .exchange()
                .expectStatus()
                .isSeeOther()
                .expectHeader()
                .valueEquals("Location", "https://localhost:3000/auth/oauth/complete")
                .expectHeader()
                .valueEquals("Cache-Control", "no-store");
    }

    @Test
    void anonymousCompletionForwardsBrowserProof() {
        client.post()
                .uri("/api/v1/auth/oauth/complete")
                .header("Origin", "https://localhost:3000")
                .header("Cookie", "__Secure-ld-oauth=test-binding")
                .header("X-OAuth-CSRF", "test-csrf")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .isEqualTo(
                        "POST|/api/v1/auth/oauth/complete|__Secure-ld-oauth=test-binding|test-csrf");
    }

    @Test
    void wrongMethodsAndUnapprovedProvidersAreNotRouted() {
        client.post()
                .uri("/api/v1/auth/github/start")
                .headers(h -> h.setBearerAuth("test-jwt"))
                .exchange()
                .expectStatus()
                .isNotFound();
        client.get()
                .uri("/api/v1/auth/oauth/complete")
                .headers(h -> h.setBearerAuth("test-jwt"))
                .exchange()
                .expectStatus()
                .isNotFound();
        client.get().uri("/api/v1/auth/google/start").exchange().expectStatus().isUnauthorized();
        client.post()
                .uri("/api/v1/auth/github/link/start")
                .exchange()
                .expectStatus()
                .isUnauthorized();
    }

    @Test
    void untrustedOriginIsRejectedAndInternalEndpointsRemainBlocked() {
        client.post()
                .uri("/api/v1/auth/oauth/complete")
                .header("Origin", "https://evil.example")
                .exchange()
                .expectStatus()
                .isForbidden();
        client.get()
                .uri("/internal/v1/authorization/evaluate")
                .headers(h -> h.setBearerAuth("test-jwt"))
                .exchange()
                .expectStatus()
                .isForbidden();
    }
}
