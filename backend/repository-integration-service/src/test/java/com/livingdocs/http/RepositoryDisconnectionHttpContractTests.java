package com.livingdocs.http;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.livingdocs.RepositoryIntegrationServiceApplication;
import com.livingdocs.exception.GitHubAuthorizationException;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.GitHubAuthorizationError;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryDisconnectOutcome;
import com.livingdocs.model.RepositoryDisconnectResult;
import com.livingdocs.service.RepositoryDisconnectionService;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Public HTTP boundary, optional body guard, RFC 9457 mapping, and Springdoc tests for API-050. */
@SpringBootTest(
        classes = RepositoryIntegrationServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.config.import=",
                "livingdocs.github.authorization.allow-local-http=true"
        })
@ActiveProfiles("db")
@AutoConfigureMockMvc
@Import(RepositoryDisconnectionHttpContractTests.TestDocsAndFraming.class)
class RepositoryDisconnectionHttpContractTests {

    private static final UUID ACTOR = UUID.fromString("15800000-0000-4000-8000-000000000001");
    private static final UUID WORKSPACE = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID REPO_CONN_ID = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final UUID GITHUB_CONN_ID = UUID.fromString("44444444-4444-4444-8444-444444444444");
    private static final String ENDPOINT = "/api/v1/repositories/" + REPO_CONN_ID + "/disconnections";

    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_liv158_http")
                    .withUsername("postgres").withPassword("test-only");
    private static final RSAKey KEY = generateKey();
    private static final HttpServer JWKS = startJwksServer();

    static {
        if (DATABASE != null) {
            DATABASE.start();
            try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), "postgres", "test-only");
                 var statement = connection.createStatement()) {
                statement.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                statement.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                statement.execute("GRANT CONNECT ON DATABASE s02_liv158_http TO ld_s02_migrator, ld_s02_app");
                statement.execute("CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator");
                statement.execute("GRANT USAGE ON SCHEMA repository TO ld_s02_app");
            } catch (SQLException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private RepositoryDisconnectionService service;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        if (DATABASE != null) {
            registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
            registry.add("spring.datasource.username", () -> "ld_s02_app");
            registry.add("spring.datasource.password", () -> "test-only");
            registry.add("spring.flyway.url", DATABASE::getJdbcUrl);
            registry.add("spring.flyway.user", () -> "ld_s02_migrator");
            registry.add("spring.flyway.password", () -> "test-only");
            registry.add("spring.flyway.schemas", () -> "repository");
            registry.add("spring.flyway.default-schema", () -> "repository");
            registry.add("spring.flyway.create-schemas", () -> false);
        }
        registry.add("livingdocs.github.authorization.jwk-set-uri",
                () -> "http://127.0.0.1:" + JWKS.getAddress().getPort() + "/.well-known/jwks.json");
    }

    @BeforeEach
    void resetMocks() {
        Mockito.reset(service);
    }

    @Test
    void disconnectWithReasonReturns200AndTypedSuccessEnvelope() throws Exception {
        Instant now = Instant.parse("2026-12-12T10:00:00Z");
        when(service.disconnect(any())).thenReturn(new RepositoryDisconnectResult(
                REPO_CONN_ID, WORKSPACE, GITHUB_CONN_ID, "987654",
                "acme/payment-api", "DISCONNECTED", "v1:13:4", 13L,
                now, "Move to another workspace", now, RepositoryDisconnectOutcome.DISCONNECTED));

        mvc.perform(post(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .header("X-Correlation-ID", "liv158-disc-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"  Move to another workspace  \"}"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("X-Correlation-ID", "liv158-disc-1"))
                .andExpect(jsonPath("$.code").value("REPOSITORY_CONNECTION_DISCONNECTED"))
                .andExpect(jsonPath("$.message").value("Repository connection disconnected"))
                .andExpect(jsonPath("$.data.repositoryConnectionId").value(REPO_CONN_ID.toString()))
                .andExpect(jsonPath("$.data.workspaceId").value(WORKSPACE.toString()))
                .andExpect(jsonPath("$.data.githubConnectionId").value(GITHUB_CONN_ID.toString()))
                .andExpect(jsonPath("$.data.externalRepoId").value("987654"))
                .andExpect(jsonPath("$.data.repositoryFullName").value("acme/payment-api"))
                .andExpect(jsonPath("$.data.status").value("DISCONNECTED"))
                .andExpect(jsonPath("$.data.configRevision").value("v1:13:4"))
                .andExpect(jsonPath("$.data.bindingRevision").value(13))
                .andExpect(jsonPath("$.data.reason").value("Move to another workspace"))
                .andExpect(jsonPath("$.data.credentialRef").doesNotExist())
                .andExpect(jsonPath("$.data.token").doesNotExist());

        verify(service).disconnect(argThat(cmd ->
                "Move to another workspace".equals(cmd.getReason())
                        && REPO_CONN_ID.equals(cmd.getRepositoryConnectionId())));
    }

    @Test
    void disconnectWithoutBodyOrWithEmptyObjectAndReplayAreSupported() throws Exception {
        Instant now = Instant.parse("2026-12-12T10:00:00Z");
        when(service.disconnect(any())).thenReturn(new RepositoryDisconnectResult(
                REPO_CONN_ID, WORKSPACE, GITHUB_CONN_ID, "987654",
                "acme/payment-api", "DISCONNECTED", "v1:13:4", 13L,
                now, null, now, RepositoryDisconnectOutcome.ALREADY_DISCONNECTED));

        mvc.perform(post(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .header("X-Correlation-ID", "liv158-empty-body"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("REPOSITORY_CONNECTION_ALREADY_DISCONNECTED"))
                .andExpect(jsonPath("$.data.status").value("DISCONNECTED"));

        mvc.perform(post(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .header("X-Correlation-ID", "liv158-empty-json")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("REPOSITORY_CONNECTION_ALREADY_DISCONNECTED"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"reason\":\"   \"}",
            "{\"unknown\":true}",
            "{malformed"
    })
    void invalidJsonOrBlankReasonOrUnknownFieldReturns400InvalidRequest(String body) throws Exception {
        mvc.perform(post(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .header("X-Correlation-ID", "liv158-bad-body")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.correlationId").value("liv158-bad-body"));
        verifyNoInteractions(service);
    }

    @Test
    void oversizedReasonAndInvalidPathUuidAndQueryParamsReturn400() throws Exception {
        String tooLong = "{\"reason\":\"" + "a".repeat(501) + "\"}";
        mvc.perform(post(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(tooLong))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        mvc.perform(post("/api/v1/repositories/not-a-uuid/disconnections")
                        .header("Authorization", "Bearer " + validUserJwt()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        mvc.perform(post(ENDPOINT + "?force=true")
                        .header("Authorization", "Bearer " + validUserJwt()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        verifyNoInteractions(service);
    }

    @Test
    void enforcesAuthnMediaTypeAcceptMethodAndPayloadLimits() throws Exception {
        mvc.perform(post(ENDPOINT))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        mvc.perform(get(ENDPOINT).header("Authorization", "Bearer " + validUserJwt()))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "POST"))
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));

        mvc.perform(delete(ENDPOINT).header("Authorization", "Bearer " + validUserJwt()))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "POST"));

        mvc.perform(put(ENDPOINT).header("Authorization", "Bearer " + validUserJwt()))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "POST"));

        mvc.perform(post(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .accept(MediaType.TEXT_PLAIN))
                .andExpect(status().isNotAcceptable())
                .andExpect(jsonPath("$.code").value("NOT_ACCEPTABLE"));

        mvc.perform(post(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("reason"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));

        mvc.perform(post(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .content("{\"reason\":\"missing content type\"}"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));

        String oversizedPayload = "{\"reason\":\"" + "x".repeat(4100) + "\"}";
        mvc.perform(post(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(oversizedPayload))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));

        verifyNoInteractions(service);
    }

    @Test
    void mapsServiceDomainAndDependencyErrorsToRfc9457Problems() throws Exception {
        for (var error : new RepositoryConnectionError[] {
                RepositoryConnectionError.FORBIDDEN_SCOPE,
                RepositoryConnectionError.REPOSITORY_NOT_FOUND,
                RepositoryConnectionError.CONFIG_CHANGED,
                RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE,
                RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE
        }) {
            Mockito.reset(service);
            when(service.disconnect(any())).thenThrow(new RepositoryConnectionException(error));
            mvc.perform(post(ENDPOINT)
                            .header("Authorization", "Bearer " + validUserJwt())
                            .header("X-Correlation-ID", "liv158-err-" + error.name()))
                    .andExpect(status().is(error.getStatus()))
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.code").value(error.name()))
                    .andExpect(jsonPath("$.correlationId").value("liv158-err-" + error.name()));
        }

        Mockito.reset(service);
        when(service.disconnect(any()))
                .thenThrow(new GitHubAuthorizationException(GitHubAuthorizationError.AUTHORIZATION_CONTEXT_UNAVAILABLE));
        mvc.perform(post(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .header("X-Correlation-ID", "liv158-err-deadline"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("REPOSITORY_PERSISTENCE_UNAVAILABLE"))
                .andExpect(jsonPath("$.correlationId").value("liv158-err-deadline"));
    }

    @Test
    void runtimeSpringdocIncludesApi050OperationAndSchemas() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/repositories/{repositoryId}/disconnections'].post.operationId")
                        .value("api050_post"))
                .andExpect(jsonPath("$.paths['/api/v1/repositories/{repositoryId}/disconnections'].post.requestBody.required")
                        .doesNotExist())
                .andExpect(jsonPath("$.components.schemas.RepositoryDisconnectRequest").exists())
                .andExpect(jsonPath("$.components.schemas.RepositoryDisconnectionView.required").isArray());
    }

    private static String validUserJwt() throws Exception {
        Instant now = Instant.now();
        var jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("liv158-test-key").build(),
                new JWTClaimsSet.Builder()
                        .subject(ACTOR.toString())
                        .issuer("urn:livingdocs:s01")
                        .audience("livingdocs-api")
                        .issueTime(Date.from(now.minusSeconds(10)))
                        .notBeforeTime(Date.from(now.minusSeconds(10)))
                        .expirationTime(Date.from(now.plusSeconds(300)))
                        .build());
        jwt.sign(new RSASSASigner(KEY));
        return jwt.serialize();
    }

    private static RSAKey generateKey() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            var pair = generator.generateKeyPair();
            return new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                    .privateKey(pair.getPrivate())
                    .keyID("liv158-test-key")
                    .build();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static HttpServer startJwksServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/.well-known/jwks.json", exchange -> {
                byte[] body = new JWKSet(KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(body);
                }
            });
            server.start();
            return server;
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestDocsAndFraming {
        @Bean
        @Order(0)
        SecurityFilterChain testOpenApiDocs(HttpSecurity http) throws Exception {
            return http.securityMatcher("/v3/api-docs/**")
                    .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                    .build();
        }
    }
}
