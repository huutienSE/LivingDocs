package com.livingdocs.http;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.livingdocs.RepositoryIntegrationServiceApplication;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.RepositoryConnectOutcome;
import com.livingdocs.model.RepositoryConnectResult;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.service.RepositoryConnectionService;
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
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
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

/** Public HTTP boundary, DTO validation, RFC 9457 mapping, and OpenAPI parity tests for API-047 (D01, D09). */
@SpringBootTest(
        classes = RepositoryIntegrationServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.config.import=",
                "livingdocs.github.authorization.allow-local-http=true"
        })
@ActiveProfiles("db")
@AutoConfigureMockMvc
@Import(RepositoryConnectionHttpContractTests.TestDocsAndFraming.class)
class RepositoryConnectionHttpContractTests {

    private static final UUID ACTOR = UUID.fromString("15200000-0000-4000-8000-000000000001");
    private static final UUID WORKSPACE = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID CONTEXT_ID = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID REPO_CONN_ID = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final UUID GITHUB_CONN_ID = UUID.fromString("44444444-4444-4444-8444-444444444444");
    private static final String ENDPOINT = "/api/v1/workspaces/" + WORKSPACE + "/repository-connections";

    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_liv152_http")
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
                statement.execute("GRANT CONNECT ON DATABASE s02_liv152_http TO ld_s02_migrator, ld_s02_app");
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
    private RepositoryConnectionService service;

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
    void validRequestCreatesConnectionWith201AndTypedSuccessEnvelope() throws Exception {
        Instant now = Instant.parse("2026-12-07T10:00:00Z");
        when(service.connect(any())).thenReturn(new RepositoryConnectResult(
                REPO_CONN_ID, WORKSPACE, GITHUB_CONN_ID, "1463763176",
                "livingdocs-org/livingdocs-core", "main", "ACTIVE", now, now, RepositoryConnectOutcome.CREATED));

        mvc.perform(post(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .header("X-Correlation-ID", "liv152-corr-create")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .content(validBody()))
                .andExpect(status().isCreated())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("X-Correlation-ID", "liv152-corr-create"))
                .andExpect(jsonPath("$.code").value("REPOSITORY_CONNECTION_CREATED"))
                .andExpect(jsonPath("$.message").value("Repository connection created"))
                .andExpect(jsonPath("$.data.repositoryConnectionId").value(REPO_CONN_ID.toString()))
                .andExpect(jsonPath("$.data.workspaceId").value(WORKSPACE.toString()))
                .andExpect(jsonPath("$.data.githubConnectionId").value(GITHUB_CONN_ID.toString()))
                .andExpect(jsonPath("$.data.externalRepoId").value("1463763176"))
                .andExpect(jsonPath("$.data.repositoryFullName").value("livingdocs-org/livingdocs-core"))
                .andExpect(jsonPath("$.data.defaultBranch").value("main"))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.createdAt").value("2026-12-07T10:00:00Z"))
                .andExpect(jsonPath("$.data.updatedAt").value("2026-12-07T10:00:00Z"))
                .andExpect(jsonPath("$.data.trackedBranch").doesNotExist())
                .andExpect(jsonPath("$.data.credentialRef").doesNotExist())
                .andExpect(jsonPath("$.data.token").doesNotExist());
    }

    @Test
    void idempotentActiveReuseReturns200WithReusedSuccessCode() throws Exception {
        Instant created = Instant.parse("2026-12-07T09:00:00Z");
        when(service.connect(any())).thenReturn(new RepositoryConnectResult(
                REPO_CONN_ID, WORKSPACE, GITHUB_CONN_ID, "1463763176",
                "livingdocs-org/livingdocs-core", "main", "ACTIVE", created, created, RepositoryConnectOutcome.REUSED));

        mvc.perform(post(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .header("X-Correlation-ID", "liv152-corr-reuse")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .content(validBody()))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("X-Correlation-ID", "liv152-corr-reuse"))
                .andExpect(jsonPath("$.code").value("REPOSITORY_CONNECTION_REUSED"))
                .andExpect(jsonPath("$.message").value("Repository connection already active"))
                .andExpect(jsonPath("$.data.repositoryConnectionId").value(REPO_CONN_ID.toString()))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"installationId\":\"183597993\",\"installationPage\":1,\"githubRepositoryId\":\"1463763176\",\"repositoryPage\":1}",
            "{\"authorizationContextId\":\"11111111-1111-4111-8111-111111111111\",\"installationPage\":1,\"githubRepositoryId\":\"1463763176\",\"repositoryPage\":1}",
            "{\"authorizationContextId\":\"11111111-1111-4111-8111-111111111111\",\"installationId\":\"183597993\",\"githubRepositoryId\":\"1463763176\",\"repositoryPage\":1}",
            "{\"authorizationContextId\":\"11111111-1111-4111-8111-111111111111\",\"installationId\":\"183597993\",\"installationPage\":1,\"repositoryPage\":1}",
            "{\"authorizationContextId\":\"11111111-1111-4111-8111-111111111111\",\"installationId\":\"183597993\",\"installationPage\":1,\"githubRepositoryId\":\"1463763176\"}"
    })
    void missingRequiredBodyFieldReturns400InvalidRequest(String incompleteJson) throws Exception {
        mvc.perform(post(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .header("X-Correlation-ID", "liv152-missing-field")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(incompleteJson))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.correlationId").value("liv152-missing-field"));
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "repositoryFullName",
            "trackedBranch",
            "tenantId",
            "actorIdentityId",
            "githubConnectionId",
            "repositoryConnectionId",
            "defaultBranch",
            "permissions",
            "token"
    })
    void unknownOrClientSuppliedAuthorityFieldsAreRejectedWith400(String extraField) throws Exception {
        String body = """
                {
                  "authorizationContextId": "%s",
                  "installationId": "183597993",
                  "installationPage": 1,
                  "githubRepositoryId": "1463763176",
                  "repositoryPage": 1,
                  "%s": "client-supplied"
                }
                """.formatted(CONTEXT_ID, extraField);

        mvc.perform(post(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());
        verifyNoInteractions(service);
    }

    private static Stream<Arguments> invalidRequests() {
        return Stream.of(
                Arguments.of("/api/v1/workspaces/not-a-uuid/repository-connections", validBody()),
                Arguments.of("/api/v1/workspaces/00000000-0000-0000-0000-000000000000/repository-connections", validBody()),
                Arguments.of(ENDPOINT, "{\"authorizationContextId\":\"bad-uuid\",\"installationId\":\"183597993\",\"installationPage\":1,\"githubRepositoryId\":\"1463763176\",\"repositoryPage\":1}"),
                Arguments.of(ENDPOINT, "{\"authorizationContextId\":\"00000000-0000-0000-0000-000000000000\",\"installationId\":\"183597993\",\"installationPage\":1,\"githubRepositoryId\":\"1463763176\",\"repositoryPage\":1}"),
                Arguments.of(ENDPOINT, "{\"authorizationContextId\":\"" + CONTEXT_ID + "\",\"installationId\":\"0\",\"installationPage\":1,\"githubRepositoryId\":\"1463763176\",\"repositoryPage\":1}"),
                Arguments.of(ENDPOINT, "{\"authorizationContextId\":\"" + CONTEXT_ID + "\",\"installationId\":\"-1\",\"installationPage\":1,\"githubRepositoryId\":\"1463763176\",\"repositoryPage\":1}"),
                Arguments.of(ENDPOINT, "{\"authorizationContextId\":\"" + CONTEXT_ID + "\",\"installationId\":\"abc\",\"installationPage\":1,\"githubRepositoryId\":\"1463763176\",\"repositoryPage\":1}"),
                Arguments.of(ENDPOINT, "{\"authorizationContextId\":\"" + CONTEXT_ID + "\",\"installationId\":\"9223372036854775808\",\"installationPage\":1,\"githubRepositoryId\":\"1463763176\",\"repositoryPage\":1}"),
                Arguments.of(ENDPOINT, "{\"authorizationContextId\":\"" + CONTEXT_ID + "\",\"installationId\":183597993,\"installationPage\":1,\"githubRepositoryId\":\"1463763176\",\"repositoryPage\":1}"),
                Arguments.of(ENDPOINT, "{\"authorizationContextId\":\"" + CONTEXT_ID + "\",\"installationId\":\"183597993\",\"installationPage\":1,\"githubRepositoryId\":\"0\",\"repositoryPage\":1}"),
                Arguments.of(ENDPOINT, "{\"authorizationContextId\":\"" + CONTEXT_ID + "\",\"installationId\":\"183597993\",\"installationPage\":1,\"githubRepositoryId\":\"-10\",\"repositoryPage\":1}"),
                Arguments.of(ENDPOINT, "{\"authorizationContextId\":\"" + CONTEXT_ID + "\",\"installationId\":\"183597993\",\"installationPage\":1,\"githubRepositoryId\":\"9223372036854775808\",\"repositoryPage\":1}"),
                Arguments.of(ENDPOINT, "{\"authorizationContextId\":\"" + CONTEXT_ID + "\",\"installationId\":\"183597993\",\"installationPage\":1,\"githubRepositoryId\":1463763176,\"repositoryPage\":1}"),
                Arguments.of(ENDPOINT, "{\"authorizationContextId\":\"" + CONTEXT_ID + "\",\"installationId\":\"183597993\",\"installationPage\":0,\"githubRepositoryId\":\"1463763176\",\"repositoryPage\":1}"),
                Arguments.of(ENDPOINT, "{\"authorizationContextId\":\"" + CONTEXT_ID + "\",\"installationId\":\"183597993\",\"installationPage\":-1,\"githubRepositoryId\":\"1463763176\",\"repositoryPage\":1}"),
                Arguments.of(ENDPOINT, "{\"authorizationContextId\":\"" + CONTEXT_ID + "\",\"installationId\":\"183597993\",\"installationPage\":\"1\",\"githubRepositoryId\":\"1463763176\",\"repositoryPage\":1}"),
                Arguments.of(ENDPOINT, "{\"authorizationContextId\":\"" + CONTEXT_ID + "\",\"installationId\":\"183597993\",\"installationPage\":1,\"githubRepositoryId\":\"1463763176\",\"repositoryPage\":0}"),
                Arguments.of(ENDPOINT, "{\"authorizationContextId\":\"" + CONTEXT_ID + "\",\"installationId\":\"183597993\",\"installationPage\":1,\"githubRepositoryId\":\"1463763176\",\"repositoryPage\":1.5}"),
                Arguments.of(ENDPOINT + "?unexpected=true", validBody())
        );
    }

    @ParameterizedTest
    @MethodSource("invalidRequests")
    void invalidPathFormatIdsNumbersOrQueryReturn400(String uri, String body) throws Exception {
        mvc.perform(post(uri)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());
        verifyNoInteractions(service);
    }

    @Test
    void unsupportedContentTypeReturns415() throws Exception {
        mvc.perform(post(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .contentType(MediaType.TEXT_PLAIN)
                        .content(validBody()))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
        verifyNoInteractions(service);
    }

    @Test
    void unacceptableAcceptHeaderReturns406() throws Exception {
        mvc.perform(post(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_PLAIN)
                        .content(validBody()))
                .andExpect(status().isNotAcceptable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("NOT_ACCEPTABLE"));
        verifyNoInteractions(service);
    }

    @Test
    void unsupportedMethodsReturn405WithAllowGetAndPost() throws Exception {
        String jwt = validUserJwt();
        for (var builder : new org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder[]{
                put(ENDPOINT), delete(ENDPOINT), patch(ENDPOINT)}) {
            mvc.perform(builder.header("Authorization", "Bearer " + jwt).content(new byte[0]))
                    .andExpect(status().isMethodNotAllowed())
                    .andExpect(header().string("Allow", "GET, POST"))
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
        }
        verifyNoInteractions(service);
    }

    @Test
    void oversizedJsonPayloadReturns413() throws Exception {
        String oversized = "{\"authorizationContextId\":\"" + CONTEXT_ID + "\",\"padding\":\"" + "a".repeat(4200) + "\"}";
        mvc.perform(post(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(oversized))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
        verifyNoInteractions(service);
    }

    @Test
    void missingJwtWithSpoofedHeadersReturns401WithBearerChallenge() throws Exception {
        mvc.perform(post(ENDPOINT)
                        .header("X-User-ID", ACTOR.toString())
                        .header("X-Tenant-ID", UUID.randomUUID().toString())
                        .header("X-User-Role", "TECHNICAL_LEAD")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody()))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"expired", "issuer", "audience", "no-kid", "non-uuid-sub"})
    void invalidUserJwtClaimsReturn401(String mode) throws Exception {
        Instant now = Instant.now();
        var claims = new JWTClaimsSet.Builder()
                .subject("non-uuid-sub".equals(mode) ? "workload:s02" : ACTOR.toString())
                .issuer("issuer".equals(mode) ? "urn:untrusted" : "urn:livingdocs:s01")
                .audience("audience".equals(mode) ? "livingdocs-s01-internal" : "livingdocs-api")
                .issueTime(Date.from(now.minusSeconds(120)))
                .notBeforeTime(Date.from(now.minusSeconds(120)))
                .expirationTime(Date.from(now.plusSeconds("expired".equals(mode) ? -60 : 300)));
        var header = new JWSHeader.Builder(JWSAlgorithm.RS256);
        if (!"no-kid".equals(mode)) {
            header.keyID("liv152-test-key");
        }
        var jwt = new SignedJWT(header.build(), claims.build());
        jwt.sign(new RSASSASigner(KEY));

        mvc.perform(post(ENDPOINT)
                        .header("Authorization", "Bearer " + jwt.serialize())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody()))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @EnumSource(value = RepositoryConnectionError.class, names = {
            "FORBIDDEN_SCOPE",
            "GITHUB_INSUFFICIENT_PERMISSIONS",
            "WORKSPACE_NOT_FOUND",
            "AUTHORIZATION_CONTEXT_NOT_FOUND",
            "AUTHORIZATION_CONTEXT_EXPIRED",
            "AUTHORIZATION_CONTEXT_CONSUMED",
            "AUTHORIZATION_CONTEXT_NOT_READY",
            "AUTHORIZATION_CONFIGURATION_CHANGED",
            "GITHUB_REAUTHORIZATION_REQUIRED",
            "INSTALLATION_SELECTION_CHANGED",
            "REPOSITORY_SELECTION_CHANGED",
            "GITHUB_INSTALLATION_SUSPENDED",
            "REPOSITORY_IDENTITY_MISMATCH",
            "REPOSITORY_CONNECTION_CONFLICT",
            "AUTHORIZATION_SERVICE_UNAVAILABLE",
            "GITHUB_VERIFICATION_UNAVAILABLE",
            "REPOSITORY_PERSISTENCE_UNAVAILABLE"
    })
    void serviceExceptionsMapToStableRfc9457StatusAndCode(RepositoryConnectionError error) throws Exception {
        when(service.connect(any())).thenThrow(new RepositoryConnectionException(error));

        mvc.perform(post(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .header("X-Correlation-ID", "liv152-err-map")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody()))
                .andExpect(status().is(error.getStatus()))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("X-Correlation-ID", "liv152-err-map"))
                .andExpect(jsonPath("$.code").value(error.name()))
                .andExpect(jsonPath("$.status").value(error.getStatus()))
                .andExpect(jsonPath("$.correlationId").value("liv152-err-map"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void runtimeOpenApiMatchesApi047Contract() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/workspaces/{workspaceId}/repository-connections'].post.operationId")
                        .value("api047_post"))
                .andExpect(jsonPath("$.paths['/api/v1/workspaces/{workspaceId}/repository-connections'].post['x-api-id']")
                        .value("API-047"))
                .andExpect(jsonPath("$.paths['/api/v1/workspaces/{workspaceId}/repository-connections'].post['x-contract-state']")
                        .value("IN_PROGRESS"))
                .andExpect(jsonPath("$.paths['/api/v1/workspaces/{workspaceId}/repository-connections'].post.responses['201'].content['application/json'].schema['$ref']")
                        .value("#/components/schemas/RepositoryConnectionApiResponse"))
                .andExpect(jsonPath("$.paths['/api/v1/workspaces/{workspaceId}/repository-connections'].post.responses['200'].content['application/json'].schema['$ref']")
                        .value("#/components/schemas/RepositoryConnectionApiResponse"))
                .andExpect(jsonPath("$.paths['/api/v1/workspaces/{workspaceId}/repository-connections'].post.responses['409'].content['application/problem+json']")
                        .exists())
                .andExpect(jsonPath("$.paths['/api/v1/workspaces/{workspaceId}/repository-connections'].post.responses['503'].content['application/problem+json']")
                        .exists())
                .andExpect(jsonPath("$.components.schemas.RepositoryConnectRequest.additionalProperties").value(false))
                .andExpect(jsonPath("$.components.schemas.RepositoryConnectRequest.required.length()").value(5))
                .andExpect(jsonPath("$.components.schemas.RepositoryConnectRequest.properties.repositoryFullName").doesNotExist())
                .andExpect(jsonPath("$.components.schemas.RepositoryConnectRequest.properties.trackedBranch").doesNotExist())
                .andExpect(jsonPath("$.components.schemas.RepositoryConnectionView.properties.trackedBranch").doesNotExist());
    }

    private static String validBody() {
        return """
                {
                  "authorizationContextId": "%s",
                  "installationId": "183597993",
                  "installationPage": 1,
                  "githubRepositoryId": "1463763176",
                  "repositoryPage": 1
                }
                """.formatted(CONTEXT_ID);
    }

    private static String validUserJwt() throws Exception {
        Instant now = Instant.now();
        var jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("liv152-test-key").build(),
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
                    .keyID("liv152-test-key")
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
