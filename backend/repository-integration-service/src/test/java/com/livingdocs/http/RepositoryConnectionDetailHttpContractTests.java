package com.livingdocs.http;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.livingdocs.RepositoryIntegrationServiceApplication;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.RepositoryConnectionAccessLevel;
import com.livingdocs.model.RepositoryConnectionDetailRecord;
import com.livingdocs.model.RepositoryConnectionDetailResult;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryConnectionStatus;
import com.livingdocs.service.RepositoryConnectionQueryService;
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

/** Public HTTP contract, projection, RFC 9457, and Springdoc tests for API-049. */
@SpringBootTest(
        classes = RepositoryIntegrationServiceApplication.class,
        properties = "spring.config.import=")
@AutoConfigureMockMvc
@ActiveProfiles("db")
@Import(RepositoryConnectionDetailHttpContractTests.SpringdocPermitConfig.class)
class RepositoryConnectionDetailHttpContractTests {

    private static final UUID ACTOR = UUID.fromString("15420000-0000-4000-8000-000000000001");
    private static final UUID WORKSPACE = UUID.fromString("15420000-0000-4000-8000-000000000002");
    private static final UUID REPO_ID = UUID.fromString("15420000-0000-4000-8000-000000000004");
    private static final UUID GITHUB_ID = UUID.fromString("15420000-0000-4000-8000-000000000005");
    private static final String PATH = "/api/v1/repositories/" + REPO_ID + "/connection";

    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_liv154_http")
                    .withUsername("postgres").withPassword("test-only");
    private static final RSAKey SIGNING_KEY;
    private static final HttpServer JWKS_SERVER;
    private static final String JWKS_URI;

    static {
        try {
            if (DATABASE != null) {
                DATABASE.start();
                try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), "postgres", "test-only");
                     var statement = connection.createStatement()) {
                    statement.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                    statement.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                    statement.execute("GRANT CONNECT ON DATABASE s02_liv154_http TO ld_s02_migrator, ld_s02_app");
                    statement.execute("CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator");
                    statement.execute("GRANT USAGE ON SCHEMA repository TO ld_s02_app");
                } catch (SQLException failure) {
                    throw new ExceptionInInitializerError(failure);
                }
            }
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            var pair = generator.generateKeyPair();
            SIGNING_KEY = new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                    .privateKey(pair.getPrivate()).keyID("liv154-http-key").build();
            byte[] jwks = new JWKSet(SIGNING_KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            JWKS_SERVER = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            JWKS_SERVER.createContext("/.well-known/jwks.json", exchange -> {
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, jwks.length);
                exchange.getResponseBody().write(jwks);
                exchange.close();
            });
            JWKS_SERVER.start();
            JWKS_URI = "http://127.0.0.1:" + JWKS_SERVER.getAddress().getPort() + "/.well-known/jwks.json";
        } catch (Exception failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private RepositoryConnectionQueryService queryService;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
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
        registry.add("livingdocs.github.authorization.jwk-set-uri", () -> JWKS_URI);
        registry.add("livingdocs.github.authorization.allow-local-http", () -> true);
        registry.add("livingdocs.github.authorization.s01-access-context-uri", () -> "http://127.0.0.1:18081/internal/v1/users/me/access-context");
    }

    @BeforeEach
    void resetMocks() {
        Mockito.reset(queryService);
    }

    @Test
    void returnsConsumerAndAdminProjectionsWithoutSecrets() throws Exception {
        Instant now = Instant.parse("2026-12-12T10:00:00Z");
        when(queryService.getDetail(any())).thenReturn(new RepositoryConnectionDetailResult(
                RepositoryConnectionAccessLevel.CONSUMER,
                new RepositoryConnectionDetailRecord(
                        REPO_ID, WORKSPACE, GITHUB_ID, "987654", "acme/payment-api", "main",
                        RepositoryConnectionStatus.ACTIVE, "v1:12:4", null, null, now, now)));

        mockMvc.perform(get(PATH)
                        .header("Authorization", "Bearer " + jwt())
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("REPOSITORY_CONNECTION_READ"))
                .andExpect(jsonPath("$.data.repositoryConnectionId").value(REPO_ID.toString()))
                .andExpect(jsonPath("$.data.externalRepoId").value("987654"))
                .andExpect(jsonPath("$.data.githubOwner").value("acme"))
                .andExpect(jsonPath("$.data.verificationMode").value("STORED_STATE"))
                .andExpect(jsonPath("$.data.githubConnectionId").doesNotExist())
                .andExpect(jsonPath("$.data.disconnectedAt").doesNotExist())
                .andExpect(jsonPath("$.data.credentialRef").doesNotExist());

        when(queryService.getDetail(any())).thenReturn(new RepositoryConnectionDetailResult(
                RepositoryConnectionAccessLevel.ADMIN,
                new RepositoryConnectionDetailRecord(
                        REPO_ID, WORKSPACE, GITHUB_ID, "987654", "acme/payments-v2", "main",
                        RepositoryConnectionStatus.DISCONNECTED, "v1:13:4", now, "Moved", now, now)));

        mockMvc.perform(get(PATH)
                        .header("Authorization", "Bearer " + jwt())
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DISCONNECTED"))
                .andExpect(jsonPath("$.data.githubOwner").value("acme"))
                .andExpect(jsonPath("$.data.githubConnectionId").value(GITHUB_ID.toString()))
                .andExpect(jsonPath("$.data.disconnectReason").value("Moved"));

        verify(queryService, Mockito.times(2)).getDetail(any());
    }

    @Test
    void enforcesAuthFramingMethodNotAllowedNotFoundAndSpringdoc() throws Exception {
        mockMvc.perform(get(PATH).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"));

        mockMvc.perform(get("/api/v1/repositories/not-a-uuid/connection")
                        .header("Authorization", "Bearer " + jwt()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        mockMvc.perform(get("/api/v1/repositories/00000000-0000-0000-0000-000000000000/connection")
                        .header("Authorization", "Bearer " + jwt()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        mockMvc.perform(get(PATH + "?extra=1")
                        .header("Authorization", "Bearer " + jwt()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        mockMvc.perform(post(PATH)
                        .header("Authorization", "Bearer " + jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "GET"));

        mockMvc.perform(get(PATH)
                        .header("Authorization", "Bearer " + jwt())
                        .accept(MediaType.TEXT_PLAIN))
                .andExpect(status().isNotAcceptable())
                .andExpect(jsonPath("$.code").value("NOT_ACCEPTABLE"));

        verifyNoInteractions(queryService);

        doThrow(new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_NOT_FOUND))
                .when(queryService).getDetail(any());
        mockMvc.perform(get(PATH)
                        .header("Authorization", "Bearer " + jwt())
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("REPOSITORY_NOT_FOUND"));

        doThrow(new RepositoryConnectionException(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE))
                .when(queryService).getDetail(any());
        mockMvc.perform(get(PATH)
                        .header("Authorization", "Bearer " + jwt())
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("AUTHORIZATION_SERVICE_UNAVAILABLE"));

        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/repositories/{repositoryId}/connection'].get.operationId").value("api049_get"))
                .andExpect(jsonPath("$.components.schemas.RepositoryConnectionDetailView.required").isArray())
                .andExpect(jsonPath("$.components.schemas.RepositoryConnectionDetailView.properties.verificationMode").exists());
    }

    private static String jwt() throws Exception {
        Instant now = Instant.now();
        var claims = new JWTClaimsSet.Builder()
                .subject(ACTOR.toString())
                .issuer("urn:livingdocs:s01")
                .audience("livingdocs-api")
                .issueTime(Date.from(now.minusSeconds(10)))
                .notBeforeTime(Date.from(now.minusSeconds(10)))
                .expirationTime(Date.from(now.plusSeconds(300)))
                .build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("liv154-http-key").build(), claims);
        jwt.sign(new RSASSASigner(SIGNING_KEY));
        return jwt.serialize();
    }

    @TestConfiguration
    static class SpringdocPermitConfig {
        @Bean
        @Order(0)
        SecurityFilterChain springdocChain(HttpSecurity http) throws Exception {
            return http.securityMatcher("/v3/api-docs", "/v3/api-docs/**")
                    .csrf(c -> c.disable())
                    .authorizeHttpRequests(a -> a.anyRequest().permitAll())
                    .build();
        }
    }
}
