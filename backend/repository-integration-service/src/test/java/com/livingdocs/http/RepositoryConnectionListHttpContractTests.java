package com.livingdocs.http;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.livingdocs.RepositoryIntegrationServiceApplication;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.RepositoryConnectionAccessLevel;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryConnectionListQuery;
import com.livingdocs.model.RepositoryConnectionListRecord;
import com.livingdocs.model.RepositoryConnectionListResult;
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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Public HTTP boundary, D02 projection, D04 pagination, and OpenAPI parity tests for API-048. */
@SpringBootTest(
        classes = RepositoryIntegrationServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.config.import=",
                "livingdocs.github.authorization.allow-local-http=true"
        })
@ActiveProfiles("db")
@AutoConfigureMockMvc
@Import(RepositoryConnectionListHttpContractTests.TestDocsAndFraming.class)
class RepositoryConnectionListHttpContractTests {

    private static final UUID ACTOR = UUID.fromString("15330000-0000-4000-8000-000000000001");
    private static final UUID WORKSPACE = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID REPO_CONN_ID = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final UUID GITHUB_CONN_ID = UUID.fromString("44444444-4444-4444-8444-444444444444");
    private static final String ENDPOINT = "/api/v1/workspaces/" + WORKSPACE + "/repository-connections";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_liv153_http")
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
                statement.execute("GRANT CONNECT ON DATABASE s02_liv153_http TO ld_s02_migrator, ld_s02_app");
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
    private RepositoryConnectionQueryService queryService;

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
        Mockito.reset(queryService);
    }

    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean private com.livingdocs.service.TrackedBranchService tracked;
    @MockitoBean private com.livingdocs.client.S01RepositoryConnectAuthorityClient trackedAuthority;
    @MockitoBean private com.livingdocs.client.GitHubInstallationTokenProvider trackedTokens;
    @MockitoBean private com.livingdocs.client.GitHubSourceClient trackedGithub;
    @Autowired private javax.sql.DataSource trackedDataSource;
    @Test void trackedBranchPutReadsBackRealDatabaseAndAtomicAudit() throws Exception {
        UUID tenant=UUID.randomUUID(),workspace=UUID.randomUUID(),repo=UUID.randomUUID(),githubId=UUID.randomUUID();
        try(var conn=trackedDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try(var scope=conn.prepareStatement("select set_config('app.tenant_id',?,true)")) {scope.setString(1,tenant.toString());scope.execute();}
            try(var insert=conn.prepareStatement("insert into repository.github_connections(github_connection_id,tenant_id,external_installation_ref,credential_ref,status) values (?,?,'42','fixture.pem','CONNECTED')")) {
                insert.setObject(1,githubId);insert.setObject(2,tenant);insert.executeUpdate();
            }
            try(var insert=conn.prepareStatement("insert into repository.repository_connections(repository_connection_id,tenant_id,workspace_id,github_connection_id,external_repo_id,repository_full_name,default_branch,status) values (?,?,?,?,'51','org/real-http','main','ACTIVE')")) {
                insert.setObject(1,repo);insert.setObject(2,tenant);insert.setObject(3,workspace);insert.setObject(4,githubId);insert.executeUpdate();
            }
            conn.commit();
        }
        when(trackedAuthority.tenant(any(),any())).thenReturn(tenant);
        var access=Mockito.mock(com.livingdocs.client.GitHubInstallationTokenProvider.RepositoryAccess.class);
        when(trackedTokens.openRepository(any(),any(),any(),any(),any())).thenReturn(access);
        var commit=Mockito.mock(com.livingdocs.client.GitHubSourceClient.CommitObservation.class);
        when(trackedGithub.readBranch(any(),any())).thenReturn(java.util.Optional.of(commit));
        String path="/api/v1/repositories/"+repo+"/tracked-branches", bearer="Bearer "+validUserJwt();
        var initial = mvc.perform(get(path).header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.trackedBranches").isEmpty()).andReturn();
        String revision = JSON.readTree(initial.getResponse().getContentAsString())
                .at("/data/configRevision").asString();
        mvc.perform(put(path).header("Authorization", bearer).contentType("application/json")
                .content("""
                        {"branches":["refs/heads/main"]}
                        """))
                .andExpect(status().isBadRequest());

        var configured = mvc.perform(put(path).header("Authorization", bearer).contentType("application/json")
                .content("""
                        {"expectedConfigRevision":"%s","trackedBranches":["refs/heads/main"]}
                        """.formatted(revision)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.trackedBranches[0]").value("refs/heads/main")).andReturn();
        String updatedRevision = JSON.readTree(configured.getResponse().getContentAsString())
                .at("/data/configRevision").asString();
        assertNotEquals(revision, updatedRevision);
        mvc.perform(put(path).header("Authorization", bearer).contentType("application/json")
                .content("""
                        {"expectedConfigRevision":"%s","trackedBranches":["refs/heads/release"]}
                        """.formatted(revision)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONFIG_CHANGED"));
        mvc.perform(get(path).header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.trackedBranches[0]").value("refs/heads/main"))
                .andExpect(jsonPath("$.data.configRevision").value(updatedRevision));
        Mockito.verify(trackedAuthority, Mockito.times(2)).authorizeRepository(
                any(), Mockito.eq(tenant), Mockito.eq(workspace), Mockito.eq(repo),
                Mockito.eq("TRACKED_BRANCH_CONFIGURE"), any());
        mvc.perform(patch(path).header("Authorization",bearer)).andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow","GET, PUT"));
    }

    @Test void trackedBranchHttpContractAndDisabledWebhook() throws Exception {
        var view=new com.livingdocs.model.TrackedBranchConfiguration(REPO_CONN_ID,"main",List.of(),"v1:1:2");
        Mockito.doReturn(view).when(tracked).read(any(),any(),any());
        Mockito.doReturn(view).when(tracked).configure(any(),any(),any(),any(),any());
        String path="/api/v1/repositories/"+REPO_CONN_ID+"/tracked-branches";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization","Bearer "+validUserJwt()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("TRACKED_BRANCHES_READ"))
                .andExpect(jsonPath("$.data.trackedBranches").isEmpty());
        mvc.perform(put(path).header("Authorization","Bearer "+validUserJwt()).contentType("application/json")
                .content("{\"expectedConfigRevision\":\"v1:1:2\",\"trackedBranches\":[]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("TRACKED_BRANCHES_CONFIGURED"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/integrations/github/webhooks"))
                .andExpect(status().isServiceUnavailable()).andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.code").value("WEBHOOK_INGRESS_DISABLED"));
    }

    @Test
    void consumerResponseContainsOnly4CommonFieldsAndOmitsAdminFieldsEvenWhenNullableFieldsAreNull() throws Exception {
        Instant now = Instant.parse("2026-12-08T10:00:00Z");
        when(queryService.list(any())).thenReturn(new RepositoryConnectionListResult(
                RepositoryConnectionAccessLevel.CONSUMER,
                List.of(
                        new RepositoryConnectionListRecord(
                                REPO_CONN_ID, GITHUB_CONN_ID, "1463763176",
                                "livingdocs-org/livingdocs-core", "main",
                                RepositoryConnectionStatus.ACTIVE, now, now),
                        new RepositoryConnectionListRecord(
                                UUID.randomUUID(), GITHUB_CONN_ID, "1463763177",
                                null, null,
                                RepositoryConnectionStatus.ACTIVE, now, now)),
                0, 20, 2L));

        String raw = mvc.perform(get(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .header("X-Correlation-ID", "liv153-consumer-ok")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("X-Correlation-ID", "liv153-consumer-ok"))
                .andExpect(jsonPath("$.code").value("REPOSITORY_CONNECTIONS_LISTED"))
                .andExpect(jsonPath("$.message").value("Repository connections listed"))
                .andExpect(jsonPath("$.data.page").value(0))
                .andExpect(jsonPath("$.data.size").value(20))
                .andExpect(jsonPath("$.data.totalElements").value(2))
                .andReturn().getResponse().getContentAsString();

        JsonNode items = JSON.readTree(raw).path("data").path("items");
        assertEquals(2, items.size());
        Set<String> expectedConsumerKeys = Set.of(
                "repositoryConnectionId", "repositoryFullName", "defaultBranch", "status");
        for (JsonNode item : items) {
            Set<String> actualKeys = new HashSet<>();
            item.propertyNames().forEach(actualKeys::add);
            assertEquals(expectedConsumerKeys, actualKeys);
            assertTrue(item.path("githubConnectionId").isMissingNode());
            assertTrue(item.path("externalRepoId").isMissingNode());
            assertTrue(item.path("createdAt").isMissingNode());
            assertTrue(item.path("updatedAt").isMissingNode());
            assertTrue(item.path("workspaceId").isMissingNode());
        }
        assertTrue(items.get(1).get("repositoryFullName").isNull());
        assertTrue(items.get(1).get("defaultBranch").isNull());
    }

    @Test
    void adminResponseContainsExact8FieldsAndNoWorkspaceIdOrSecrets() throws Exception {
        Instant now = Instant.parse("2026-12-08T10:00:00Z");
        when(queryService.list(any())).thenReturn(new RepositoryConnectionListResult(
                RepositoryConnectionAccessLevel.ADMIN,
                List.of(new RepositoryConnectionListRecord(
                        REPO_CONN_ID, GITHUB_CONN_ID, "1463763176",
                        "livingdocs-org/livingdocs-core", "main",
                        RepositoryConnectionStatus.REAUTHORIZATION_REQUIRED, now, now)),
                0, 20, 1L));

        String raw = mvc.perform(get(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .header("X-Correlation-ID", "liv153-admin-ok")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("REPOSITORY_CONNECTIONS_LISTED"))
                .andReturn().getResponse().getContentAsString();

        JsonNode item = JSON.readTree(raw).path("data").path("items").get(0);
        Set<String> actualKeys = new HashSet<>();
        item.propertyNames().forEach(actualKeys::add);
        assertEquals(Set.of(
                "repositoryConnectionId", "repositoryFullName", "defaultBranch", "status",
                "githubConnectionId", "externalRepoId", "createdAt", "updatedAt"),
                actualKeys);
        assertTrue(item.path("workspaceId").isMissingNode());
        assertTrue(item.path("credentialRef").isMissingNode());
        assertTrue(item.path("token").isMissingNode());
        assertEquals("REAUTHORIZATION_REQUIRED", item.path("status").asString());
    }

    @Test
    void adminResponseWithUnknownStatusFailsClosedWith503PersistenceUnavailable() throws Exception {
        Instant now = Instant.parse("2026-12-08T10:00:00Z");
        when(queryService.list(any())).thenReturn(new RepositoryConnectionListResult(
                RepositoryConnectionAccessLevel.ADMIN,
                List.of(new RepositoryConnectionListRecord(
                        REPO_CONN_ID, GITHUB_CONN_ID, "1463763176",
                        "livingdocs-org/livingdocs-core", "main",
                        "FUTURE_UNKNOWN", now, now)),
                0, 20, 1L));

        String raw = mvc.perform(get(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("REPOSITORY_PERSISTENCE_UNAVAILABLE"))
                .andReturn().getResponse().getContentAsString();

        assertFalse(raw.contains("FUTURE_UNKNOWN"));
    }

    @Test
    void defaultPaginationUsesConfiguredDefaultPageSizeAndExplicitPageSizePassesThrough() throws Exception {
        when(queryService.list(any())).thenReturn(new RepositoryConnectionListResult(
                RepositoryConnectionAccessLevel.CONSUMER, List.of(), 0, 20, 0L));

        mvc.perform(get(ENDPOINT).header("Authorization", "Bearer " + validUserJwt()))
                .andExpect(status().isOk());

        ArgumentCaptor<RepositoryConnectionListQuery> captor = ArgumentCaptor.forClass(RepositoryConnectionListQuery.class);
        verify(queryService).list(captor.capture());
        assertEquals(0, captor.getValue().getPage());
        assertEquals(20, captor.getValue().getSize());
        assertTrue(captor.getValue().isDefaultSizeUsed());

        Mockito.reset(queryService);
        when(queryService.list(any())).thenReturn(new RepositoryConnectionListResult(
                RepositoryConnectionAccessLevel.CONSUMER, List.of(), 2, 50, 0L));

        mvc.perform(get(ENDPOINT + "?page=2&size=50").header("Authorization", "Bearer " + validUserJwt()))
                .andExpect(status().isOk());

        verify(queryService).list(captor.capture());
        assertEquals(2, captor.getValue().getPage());
        assertEquals(50, captor.getValue().getSize());
        assertFalse(captor.getValue().isDefaultSizeUsed());
    }

    private static Stream<Arguments> invalidQueryOrPathRequests() {
        return Stream.of(
                Arguments.of("/api/v1/workspaces/not-a-uuid/repository-connections"),
                Arguments.of("/api/v1/workspaces/00000000-0000-0000-0000-000000000000/repository-connections"),
                Arguments.of(ENDPOINT + "?page=-1"),
                Arguments.of(ENDPOINT + "?page=abc"),
                Arguments.of(ENDPOINT + "?page=+1"),
                Arguments.of(ENDPOINT + "?page="),
                Arguments.of(ENDPOINT + "?size=0"),
                Arguments.of(ENDPOINT + "?size=-5"),
                Arguments.of(ENDPOINT + "?size=101"),
                Arguments.of(ENDPOINT + "?size=abc"),
                Arguments.of(ENDPOINT + "?sort=repositoryFullName,asc"),
                Arguments.of(ENDPOINT + "?unknown=true"),
                Arguments.of(ENDPOINT + "?page=0&page=1"),
                Arguments.of(ENDPOINT + "?size=10&size=20")
        );
    }

    @ParameterizedTest
    @MethodSource("invalidQueryOrPathRequests")
    void invalidPaginationSortUnknownDuplicateParamsOrBadWorkspaceUuidReturn400(String uri) throws Exception {
        mvc.perform(get(uri).header("Authorization", "Bearer " + validUserJwt()))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());
        verifyNoInteractions(queryService);
    }

    @Test
    void missingJwtWithSpoofedHeadersReturns401WithBearerChallenge() throws Exception {
        mvc.perform(get(ENDPOINT)
                        .header("X-User-ID", ACTOR.toString())
                        .header("X-Tenant-ID", UUID.randomUUID().toString())
                        .header("X-User-Role", "TENANT_OWNER"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        verifyNoInteractions(queryService);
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
            header.keyID("liv153-test-key");
        }
        var jwt = new SignedJWT(header.build(), claims.build());
        jwt.sign(new RSASSASigner(KEY));

        mvc.perform(get(ENDPOINT).header("Authorization", "Bearer " + jwt.serialize()))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        verifyNoInteractions(queryService);
    }

    @Test
    void unacceptableAcceptHeaderReturns406() throws Exception {
        mvc.perform(get(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .accept(MediaType.TEXT_PLAIN))
                .andExpect(status().isNotAcceptable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("NOT_ACCEPTABLE"));
        verifyNoInteractions(queryService);
    }

    @Test
    void unsupportedMethodsReturn405WithAllowGetAndPost() throws Exception {
        String jwt = validUserJwt();
        for (var builder : new org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder[]{
                put(ENDPOINT), delete(ENDPOINT), patch(ENDPOINT)}) {
            mvc.perform(builder.header("Authorization", "Bearer " + jwt))
                    .andExpect(status().isMethodNotAllowed())
                    .andExpect(header().string("Allow", "GET, POST"))
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
        }
        verifyNoInteractions(queryService);
    }

    @ParameterizedTest
    @EnumSource(value = RepositoryConnectionError.class, names = {
            "WORKSPACE_NOT_FOUND",
            "AUTHORIZATION_SERVICE_UNAVAILABLE",
            "REPOSITORY_PERSISTENCE_UNAVAILABLE"
    })
    void serviceErrorsMapToStableRfc9457Responses(RepositoryConnectionError error) throws Exception {
        when(queryService.list(any())).thenThrow(new RepositoryConnectionException(error));

        mvc.perform(get(ENDPOINT)
                        .header("Authorization", "Bearer " + validUserJwt())
                        .header("X-Correlation-ID", "liv153-err-map"))
                .andExpect(status().is(error.getStatus()))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("X-Correlation-ID", "liv153-err-map"))
                .andExpect(jsonPath("$.code").value(error.name()))
                .andExpect(jsonPath("$.status").value(error.getStatus()))
                .andExpect(jsonPath("$.correlationId").value("liv153-err-map"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void runtimeOpenApiMatchesApi048Contract() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/workspaces/{workspaceId}/repository-connections'].get.operationId")
                        .value("api048_get"))
                .andExpect(jsonPath("$.paths['/api/v1/workspaces/{workspaceId}/repository-connections'].get['x-api-id']")
                        .value("API-048"))
                .andExpect(jsonPath("$.paths['/api/v1/workspaces/{workspaceId}/repository-connections'].get['x-contract-state']")
                        .value("IN_PROGRESS"))
                .andExpect(jsonPath("$.paths['/api/v1/workspaces/{workspaceId}/repository-connections'].get.responses['200'].content['application/json'].schema['$ref']")
                        .value("#/components/schemas/RepositoryConnectionListApiResponse"))
                .andExpect(jsonPath("$.paths['/api/v1/workspaces/{workspaceId}/repository-connections'].get.responses['405'].headers.Allow.schema.enum[0]")
                        .value("GET, POST"))
                .andExpect(jsonPath("$.paths['/api/v1/workspaces/{workspaceId}/repository-connections'].get.responses['503'].content['application/problem+json']")
                        .exists())
                .andExpect(jsonPath("$.components.schemas.RepositoryConnectionListItemView.properties.githubConnectionId")
                        .doesNotExist())
                .andExpect(jsonPath("$.components.schemas.AdminRepositoryConnectionListItemView.properties.workspaceId")
                        .doesNotExist());
    }

    private static String validUserJwt() throws Exception {
        Instant now = Instant.now();
        var jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("liv153-test-key").build(),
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
                    .keyID("liv153-test-key")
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
