package com.livingdocs.gateway;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "JWT_ISSUER_URI=https://issuer.example.test", "JWT_AUDIENCE=livingdocs-api",
            "management.server.port=0", "GATEWAY_GITHUB_LOGIN_ENABLED=true",
            "GATEWAY_GOOGLE_LOGIN_ENABLED=true", "GATEWAY_ALLOWED_ORIGINS=https://localhost:3000"
        })
@AutoConfigureWebTestClient
class OAuthProvidersEnabledIntegrationTest {
    private static final DisposableServer S01 =
            HttpServer.create()
                    .host("127.0.0.1")
                    .port(0)
                    .handle((request, response) -> response.sendString(Mono.just(request.uri())))
                    .bindNow();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry p) {
        p.add("S01_SERVICE_URI", () -> "http://127.0.0.1:" + S01.port());
    }

    @Autowired WebTestClient client;
    @MockitoBean ReactiveJwtDecoder decoder;

    @Test
    void onlyTheTwoEnabledProvidersAndSharedCompletionAreAnonymous() {
        for (String provider : new String[] {"github", "google"}) {
            for (String action : new String[] {"start", "callback"}) {
                String path = "/api/v1/auth/" + provider + "/" + action;
                client.get()
                        .uri(path)
                        .exchange()
                        .expectStatus()
                        .isOk()
                        .expectBody(String.class)
                        .isEqualTo(path);
                client.post().uri(path).exchange().expectStatus().isUnauthorized();
            }
            client.post()
                    .uri("/api/v1/auth/" + provider + "/link/start")
                    .exchange()
                    .expectStatus()
                    .isUnauthorized();
        }
        client.post()
                .uri("/api/v1/auth/oauth/complete")
                .header("Origin", "https://localhost:3000")
                .exchange()
                .expectStatus()
                .isOk();
        client.get().uri("/api/v1/auth/microsoft/start").exchange().expectStatus().isUnauthorized();
        client.get()
                .uri("/api/v1/auth/google/start/nearby")
                .exchange()
                .expectStatus()
                .isUnauthorized();
    }

    @AfterAll
    static void close() {
        S01.disposeNow();
    }
}
