
package com.livingdocs.gateway;

import java.time.Instant;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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

import static org.mockito.Mockito.when;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "JWT_ISSUER_URI=https://issuer.example.test",
                "JWT_AUDIENCE=livingdocs-api",
                "management.server.port=0",
                "GATEWAY_GITHUB_LOGIN_ENABLED=false",
                "GATEWAY_GOOGLE_LOGIN_ENABLED=false",
                "GATEWAY_ALLOWED_ORIGINS=http://localhost:3000"
        }
)
@AutoConfigureWebTestClient
class GatewayRoutingIntegrationTest {

    private static final DisposableServer S01 = startStub("S01");
    private static final DisposableServer S02 = startStub("S02");
    private static final DisposableServer S04 = startStub("S04");

    @DynamicPropertySource
    static void configureDownstreamUris(DynamicPropertyRegistry registry) {
        registry.add("S01_SERVICE_URI",
                () -> "http://127.0.0.1:" + S01.port());
        registry.add("S02_SERVICE_URI",
                () -> "http://127.0.0.1:" + S02.port());
        registry.add("S04_SERVICE_URI",
                () -> "http://127.0.0.1:" + S04.port());
    }

    private static DisposableServer startStub(String service) {
        return HttpServer.create()
                .host("127.0.0.1")
                .port(0)
                .handle((request, response) -> response
                        .header("Content-Type", "text/plain")
                        .sendString(Mono.just(
                                service + "|"
                                        + request.method().name() + "|"
                                        + request.uri() + "|"
                                        + request.requestHeaders()
                                        .get("X-Correlation-ID")
                        )))
                .bindNow();
    }

    @Autowired
    WebTestClient client;

    @MockitoBean
    ReactiveJwtDecoder jwtDecoder;

    @BeforeEach
    void configureJwt() {
        Instant now = Instant.now();

        Jwt jwt = Jwt.withTokenValue("routing-token")
                .header("alg", "RS256")
                .subject("test-user")
                .issuedAt(now)
                .expiresAt(now.plusSeconds(3600))
                .build();

        when(jwtDecoder.decode("routing-token"))
                .thenReturn(Mono.just(jwt));
    }

    @Test
    void routesIdentityRequestToS01() {
        client.get()
                .uri("/api/v1/users/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer routing-token")
                .header("X-Correlation-ID", "b2-s01")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Correlation-ID", "b2-s01")
                .expectBody(String.class)
                .isEqualTo("S01|GET|/api/v1/users/me|b2-s01");
    }

    @Test
    void routesAllFourUserAccountApisToS01AndRequiresJwt() {
        String profile = "/api/v1/users/me";
        String preferences = profile + "/notification-preferences";
        client.get().uri(profile).exchange().expectStatus().isUnauthorized();
        client.patch().uri(profile).bodyValue("{\"displayName\":\"Alice\"}")
                .exchange().expectStatus().isUnauthorized();
        client.get().uri(preferences).exchange().expectStatus().isUnauthorized();
        client.patch().uri(preferences).bodyValue("{\"emailEnabled\":false}")
                .exchange().expectStatus().isUnauthorized();

        client.get().uri(profile).headers(headers -> headers.setBearerAuth("routing-token"))
                .header("X-Correlation-ID", "liv204-api007").exchange().expectStatus().isOk()
                .expectBody(String.class).isEqualTo("S01|GET|" + profile + "|liv204-api007");
        client.patch().uri(profile).headers(headers -> headers.setBearerAuth("routing-token"))
                .header("X-Correlation-ID", "liv204-api008").bodyValue("{\"displayName\":\"Alice\"}")
                .exchange().expectStatus().isOk()
                .expectBody(String.class).isEqualTo("S01|PATCH|" + profile + "|liv204-api008");
        client.get().uri(preferences).headers(headers -> headers.setBearerAuth("routing-token"))
                .header("X-Correlation-ID", "liv204-api009").exchange().expectStatus().isOk()
                .expectBody(String.class).isEqualTo("S01|GET|" + preferences + "|liv204-api009");
        client.patch().uri(preferences).headers(headers -> headers.setBearerAuth("routing-token"))
                .header("X-Correlation-ID", "liv204-api010").bodyValue("{\"emailEnabled\":false}")
                .exchange().expectStatus().isOk()
                .expectBody(String.class).isEqualTo("S01|PATCH|" + preferences + "|liv204-api010");
    }

    @Test
    void routesPlatformQueueDecisionsAndProvisioningWithJwt() {
        String queue = "/api/v1/platform/tenant-provisioning-requests";
        String decision = queue + "/22222222-2222-4222-8222-222222222222/decisions";
        client.get().uri(queue).exchange().expectStatus().isUnauthorized();
        client.post().uri(decision).exchange().expectStatus().isUnauthorized();
        client.get().uri(queue).headers(headers -> headers.setBearerAuth("routing-token"))
                .header("X-Correlation-ID", "liv191-queue").exchange().expectStatus().isOk()
                .expectBody(String.class).isEqualTo("S01|GET|" + queue + "|liv191-queue");
        client.post().uri(decision).headers(headers -> headers.setBearerAuth("routing-token"))
                .header("X-Correlation-ID", "liv191-decision").exchange().expectStatus().isOk()
                .expectBody(String.class).isEqualTo("S01|POST|" + decision + "|liv191-decision");
        String provision = "/api/v1/platform/tenants";
        client.post().uri(provision).exchange().expectStatus().isUnauthorized();
        client.post().uri(provision).headers(headers -> headers.setBearerAuth("routing-token"))
                .header("X-Correlation-ID", "liv192-provision").exchange().expectStatus().isOk()
                .expectBody(String.class).isEqualTo("S01|POST|" + provision + "|liv192-provision");
        client.patch().uri(provision).headers(headers -> headers.setBearerAuth("routing-token"))
                .exchange().expectStatus().isNotFound();
    }

    @Test
    void routesExactPlatformAdministrationMethodsAndRequiresJwt() {
        String id = "55555555-5555-4555-8555-555555555555";
        String root = "/api/v1/platform";
        for (String path : new String[]{"/overview", "/tenants", "/tenants/" + id,
                "/identities", "/identities/" + id, "/s01/audit-events"}) {
            client.get().uri(root + path).exchange().expectStatus().isUnauthorized();
            client.get().uri(root + path).headers(headers -> headers.setBearerAuth("routing-token"))
                    .header("X-Correlation-ID", "liv194-read").exchange().expectStatus().isOk()
                    .expectBody(String.class).isEqualTo("S01|GET|" + root + path + "|liv194-read");
        }
        for (String path : new String[]{"/tenants/" + id + "/status", "/identities/" + id + "/status",
                "/identities/" + id + "/platform-admin"}) {
            client.put().uri(root + path).exchange().expectStatus().isUnauthorized();
            client.put().uri(root + path).headers(headers -> headers.setBearerAuth("routing-token"))
                    .header("X-Correlation-ID", "liv194-write").exchange().expectStatus().isOk()
                    .expectBody(String.class).isEqualTo("S01|PUT|" + root + path + "|liv194-write");
            client.post().uri(root + path).headers(headers -> headers.setBearerAuth("routing-token"))
                    .exchange().expectStatus().isNotFound();
        }
        client.get().uri(root + "/audit-events").headers(headers -> headers.setBearerAuth("routing-token"))
                .exchange().expectStatus().isNotFound();
    }

    @Test
    void cookieSessionRoutesDoNotDependOnAnAccessJwt() {
        for (String path : new String[]{"/api/v1/auth/refresh", "/api/v1/auth/logout"}) {
            client.post().uri(path).header("Origin", "http://localhost:3000")
                    .header("Authorization", "Bearer expired-jwt")
                    .header("X-Correlation-ID", "liv187-cookie")
                    .exchange().expectStatus().isOk()
                    .expectBody(String.class).isEqualTo("S01|POST|" + path + "|liv187-cookie");
            client.get().uri(path).exchange().expectStatus().isUnauthorized();
        }
        org.mockito.Mockito.verify(jwtDecoder, org.mockito.Mockito.never()).decode("expired-jwt");
    }

    @Test
    void onlyTheExactGitHubGetCallbackBypassesUserJwt() {
        String callback="/api/v1/integrations/github/authorization/callback";
        client.get().uri(callback+"?state=fixture&code=fixture")
                .header("Authorization","Bearer callback-invalid").header("X-Correlation-ID","liv151-callback")
                .exchange().expectStatus().isOk().expectHeader().valueEquals("Cache-Control","no-store")
                .expectBody(String.class).isEqualTo("S02|GET|"+callback+"?state=fixture&code=fixture|liv151-callback");
        org.mockito.Mockito.verify(jwtDecoder,org.mockito.Mockito.never()).decode("callback-invalid");
        client.post().uri(callback).exchange().expectStatus().isUnauthorized();
        client.get().uri(callback+"/nearby").exchange().expectStatus().isUnauthorized();
        client.get().uri("/api/v1/auth/github/callback").exchange().expectStatus().isUnauthorized();
    }

    @Test
    void onboardingHelpersRequireJwtAndRouteOnlyTheirExactMethodAndPath() {
        String base="/api/v1/integrations/github/authorization-contexts";
        String id="15100000-0000-4000-8000-000000000009";
        String[] paths={base,base+"/"+id+"/installations",base+"/"+id+"/installations/15110/repositories",base+"/"+id};
        org.springframework.http.HttpMethod[] methods={org.springframework.http.HttpMethod.POST,org.springframework.http.HttpMethod.GET,
                org.springframework.http.HttpMethod.GET,org.springframework.http.HttpMethod.DELETE};
        for(int i=0;i<paths.length;i++) {
            client.method(methods[i]).uri(paths[i]).exchange().expectStatus().isUnauthorized()
                    .expectHeader().valueEquals("Cache-Control","no-store")
                    .expectHeader().contentTypeCompatibleWith("application/problem+json")
                    .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
            client.method(methods[i]).uri(paths[i]).header("Authorization","Bearer routing-token")
                    .header("X-Correlation-ID","liv151-helper").exchange().expectStatus().isOk()
                    .expectHeader().valueEquals("Cache-Control","no-store")
                    .expectBody(String.class).isEqualTo("S02|"+methods[i]+"|"+paths[i]+"|liv151-helper");
        }
        client.put().uri(base+"/"+id).header("Authorization","Bearer routing-token").exchange().expectStatus().isNotFound();
    }

    @Test
    void routesRepositoryGrantLifecycleOnlyWithUserJwt() {
        String path = "/api/v1/tenants/t-1/workspaces/w-1/repository-grants";
        client.get().uri(path).exchange().expectStatus().isUnauthorized();
        client.get().uri(path).header(HttpHeaders.AUTHORIZATION, "Bearer routing-token")
                .header("X-Correlation-ID", "liv162-get")
                .exchange().expectStatus().isOk().expectBody(String.class)
                .isEqualTo("S01|GET|" + path + "|liv162-get");
        client.post().uri(path + "/g-1/verify")
                .header(HttpHeaders.AUTHORIZATION, "Bearer routing-token")
                .header("X-Correlation-ID", "liv162-verify")
                .exchange().expectStatus().isOk().expectBody(String.class)
                .isEqualTo("S01|POST|" + path + "/g-1/verify|liv162-verify");
    }

    @Test
    void routesTenantWorkspaceAdministrationAndKeepsInternalPathsPrivate() {
        String base = "/api/v1/tenants/t-1";
        String member = base + "/workspaces/w-1/memberships/m-1";
        client.get().uri("/api/v1/users/me/tenant-invitations")
                .exchange().expectStatus().isUnauthorized();
        client.get().uri(base + "/memberships")
                .header(HttpHeaders.AUTHORIZATION, "Bearer routing-token")
                .header("X-Correlation-ID", "liv163-list")
                .exchange().expectStatus().isOk().expectBody(String.class)
                .isEqualTo("S01|GET|" + base + "/memberships|liv163-list");
        client.post().uri(base + "/invitations")
                .header(HttpHeaders.AUTHORIZATION, "Bearer routing-token")
                .header("X-Correlation-ID", "liv163-invite")
                .exchange().expectStatus().isOk().expectBody(String.class)
                .isEqualTo("S01|POST|" + base + "/invitations|liv163-invite");
        client.put().uri(member + "/roles")
                .header(HttpHeaders.AUTHORIZATION, "Bearer routing-token")
                .header("X-Correlation-ID", "liv163-roles")
                .exchange().expectStatus().isOk().expectBody(String.class)
                .isEqualTo("S01|PUT|" + member + "/roles|liv163-roles");
        client.delete().uri(member)
                .header(HttpHeaders.AUTHORIZATION, "Bearer routing-token")
                .header("X-Correlation-ID", "liv163-revoke")
                .exchange().expectStatus().isOk().expectBody(String.class)
                .isEqualTo("S01|DELETE|" + member + "|liv163-revoke");
        client.get().uri("/internal/v1/tenant-invitations")
                .header(HttpHeaders.AUTHORIZATION, "Bearer routing-token")
                .exchange().expectStatus().isForbidden();
    }

    @Test
    void routesOwnerQueuesOnlyThroughAuthenticatedGet() {
        String base = "/api/v1/tenants/t-1";
        for (String path : new String[]{base + "/invitations?page=0&size=20",
                base + "/repository-grants?page=0&size=20"}) {
            client.get().uri(path).exchange().expectStatus().isUnauthorized();
            client.get().uri(path).header(HttpHeaders.AUTHORIZATION, "Bearer routing-token")
                    .header("X-Correlation-ID", "liv187-owner")
                    .exchange().expectStatus().isOk().expectBody(String.class)
                    .isEqualTo("S01|GET|" + path + "|liv187-owner");
        }
    }

    @Test
    void routesRepositoryRequestToS02() {
        client.get()
                .uri("/api/v1/repositories/repo-1/connection")
                .header(HttpHeaders.AUTHORIZATION, "Bearer routing-token")
                .header("X-Correlation-ID", "b2-s02")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class)
                .isEqualTo(
                        "S02|GET|/api/v1/repositories/repo-1/connection|b2-s02"
                );
    }

    @Test
    void routesDocumentRequestToS04() {
        client.get()
                .uri("/api/v1/documents/doc-1")
                .header(HttpHeaders.AUTHORIZATION, "Bearer routing-token")
                .header("X-Correlation-ID", "b2-s04")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class)
                .isEqualTo("S04|GET|/api/v1/documents/doc-1|b2-s04");
    }

    @Test
    void publicLoginDoesNotRequireJwt() {
        client.post()
                .uri("/api/v1/auth/login")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class)
                .value(body ->
                        org.junit.jupiter.api.Assertions.assertTrue(
                                body.startsWith("S01|POST|/api/v1/auth/login|")
                        )
                );
    }

    @Test
    void protectedRouteWithoutJwtReturns401() {
        client.get()
                .uri("/api/v1/documents/doc-1")
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void unapprovedPathIsNotRouted() {
        client.get()
                .uri("/api/v1/documents/doc-1/private")
                .header(HttpHeaders.AUTHORIZATION, "Bearer routing-token")
                .exchange()
                .expectStatus().isNotFound();
    }

    @Test
    void internalPathRemainsBlocked() {
        client.get()
                .uri("/internal/v1/source/resolve")
                .header(HttpHeaders.AUTHORIZATION, "Bearer routing-token")
                .exchange()
                .expectStatus().isForbidden();
    }

    @AfterAll
    static void stopStubs() {
        S01.disposeNow();
        S02.disposeNow();
        S04.disposeNow();
    }
    @Test
    void oauthLoginIsClosedByDefault() {
        client.get().uri("/api/v1/auth/github/start").exchange().expectStatus().isUnauthorized();
        client.get().uri("/api/v1/auth/google/start").exchange().expectStatus().isUnauthorized();
        client.get().uri("/api/v1/auth/google/callback").exchange().expectStatus().isUnauthorized();
        client.post().uri("/api/v1/auth/oauth/complete").exchange().expectStatus().isUnauthorized();
    }

}
