package com.livingdocs.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.livingdocs.RepositoryIntegrationServiceApplication;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.model.RepositoryConnectionAccessLevel;
import com.livingdocs.model.RepositoryConnectionDetailQuery;
import com.livingdocs.model.RepositoryConnectionDetailRecord;
import com.livingdocs.model.RepositoryConnectionDetailResult;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryConnectionReadAuthorization;
import com.livingdocs.model.RepositoryConnectionStatus;
import com.livingdocs.model.S01AccessSnapshot;
import com.livingdocs.repository.RepositoryConnectionDetailStore;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Unit tests for RepositoryConnectionQueryService.getDetail (API-049). */
@SpringBootTest(
        classes = RepositoryIntegrationServiceApplication.class,
        properties = "spring.config.import=")
@ActiveProfiles("db")
class RepositoryConnectionDetailServiceTests {

    private static final UUID ACTOR = UUID.fromString("15410000-0000-4000-8000-000000000001");
    private static final UUID WORKSPACE = UUID.fromString("15410000-0000-4000-8000-000000000002");
    private static final UUID TENANT = UUID.fromString("15410000-0000-4000-8000-000000000003");
    private static final UUID REPO_ID = UUID.fromString("15410000-0000-4000-8000-000000000004");
    private static final UUID GITHUB_ID = UUID.fromString("15410000-0000-4000-8000-000000000005");

    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_liv154_svc")
                    .withUsername("postgres").withPassword("test-only");

    static {
        if (DATABASE != null) {
            DATABASE.start();
            try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), "postgres", "test-only");
                 var statement = connection.createStatement()) {
                statement.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                statement.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                statement.execute("GRANT CONNECT ON DATABASE s02_liv154_svc TO ld_s02_migrator, ld_s02_app");
                statement.execute("CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator");
                statement.execute("GRANT USAGE ON SCHEMA repository TO ld_s02_app");
            } catch (SQLException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    @Autowired
    private RepositoryConnectionQueryService queryService;

    @MockitoBean
    private S01RepositoryConnectionReadAuthority readAuthority;

    @MockitoBean
    private RepositoryConnectionDetailStore detailStore;

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        if (DATABASE == null) {
            return;
        }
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

    @Test
    void adminReadsDisconnectedConnectionWithOperationalMetadata() {
        var actor = new GitHubAuthorizationUser(ACTOR, "user-jwt");
        var snapshot = new S01AccessSnapshot(TENANT, Set.of("TENANT_ADMIN"), 1L, Instant.now(), Map.of());
        var record = sampleRecord(RepositoryConnectionStatus.DISCONNECTED);
        when(readAuthority.readSnapshot(actor, "corr-1")).thenReturn(snapshot);
        when(detailStore.findById(TENANT, REPO_ID)).thenReturn(Optional.of(record));
        when(readAuthority.authorizeWorkspaceFromSnapshot(snapshot, actor, WORKSPACE))
                .thenReturn(new RepositoryConnectionReadAuthorization(
                        ACTOR, TENANT, WORKSPACE, RepositoryConnectionAccessLevel.ADMIN, Set.of(), 1L, Instant.now()));

        RepositoryConnectionDetailResult result = queryService.getDetail(
                new RepositoryConnectionDetailQuery(actor, REPO_ID, "corr-1"));

        assertEquals(RepositoryConnectionAccessLevel.ADMIN, result.getAccessLevel());
        assertEquals(RepositoryConnectionStatus.DISCONNECTED, result.getRecord().getStatus());
        assertEquals("987654", result.getRecord().getExternalRepoId());
    }

    @Test
    void consumerReadsActiveGrantedConnectionAndIsBlockedOnDisconnected() {
        var actor = new GitHubAuthorizationUser(ACTOR, "user-jwt");
        var snapshot = new S01AccessSnapshot(TENANT, Set.of(), 1L, Instant.now(), Map.of());
        when(readAuthority.readSnapshot(actor, "corr-2")).thenReturn(snapshot);
        when(readAuthority.authorizeWorkspaceFromSnapshot(snapshot, actor, WORKSPACE))
                .thenReturn(new RepositoryConnectionReadAuthorization(
                        ACTOR, TENANT, WORKSPACE, RepositoryConnectionAccessLevel.CONSUMER, Set.of(REPO_ID), 1L, Instant.now()));

        when(detailStore.findById(TENANT, REPO_ID)).thenReturn(Optional.of(sampleRecord(RepositoryConnectionStatus.ACTIVE)));
        RepositoryConnectionDetailResult ok = queryService.getDetail(
                new RepositoryConnectionDetailQuery(actor, REPO_ID, "corr-2"));
        assertEquals(RepositoryConnectionAccessLevel.CONSUMER, ok.getAccessLevel());

        when(detailStore.findById(TENANT, REPO_ID)).thenReturn(Optional.of(sampleRecord(RepositoryConnectionStatus.DISCONNECTED)));
        RepositoryConnectionException ex = assertThrows(RepositoryConnectionException.class, () ->
                queryService.getDetail(new RepositoryConnectionDetailQuery(actor, REPO_ID, "corr-2")));
        assertEquals(RepositoryConnectionError.REPOSITORY_NOT_FOUND, ex.getError());
    }

    @Test
    void consumerWithoutRepositoryGrantGetsRepositoryNotFound() {
        var actor = new GitHubAuthorizationUser(ACTOR, "user-jwt");
        var snapshot = new S01AccessSnapshot(TENANT, Set.of(), 1L, Instant.now(), Map.of());
        when(readAuthority.readSnapshot(actor, "corr-3")).thenReturn(snapshot);
        when(detailStore.findById(TENANT, REPO_ID)).thenReturn(Optional.of(sampleRecord(RepositoryConnectionStatus.ACTIVE)));
        when(readAuthority.authorizeWorkspaceFromSnapshot(snapshot, actor, WORKSPACE))
                .thenReturn(new RepositoryConnectionReadAuthorization(
                        ACTOR, TENANT, WORKSPACE, RepositoryConnectionAccessLevel.CONSUMER, Set.of(), 1L, Instant.now()));

        RepositoryConnectionException ex = assertThrows(RepositoryConnectionException.class, () ->
                queryService.getDetail(new RepositoryConnectionDetailQuery(actor, REPO_ID, "corr-3")));
        assertEquals(RepositoryConnectionError.REPOSITORY_NOT_FOUND, ex.getError());
    }

    @Test
    void mapsWorkspaceNotFoundToRepositoryNotFoundAndFailsClosedOnS01OrUnknownStatus() {
        var actor = new GitHubAuthorizationUser(ACTOR, "user-jwt");
        var snapshot = new S01AccessSnapshot(TENANT, Set.of("TENANT_ADMIN"), 1L, Instant.now(), Map.of());
        when(readAuthority.readSnapshot(actor, "corr-4")).thenReturn(snapshot);
        when(detailStore.findById(TENANT, REPO_ID)).thenReturn(Optional.of(sampleRecord("UNKNOWN_STATUS")));
        when(readAuthority.authorizeWorkspaceFromSnapshot(snapshot, actor, WORKSPACE))
                .thenReturn(new RepositoryConnectionReadAuthorization(
                        ACTOR, TENANT, WORKSPACE, RepositoryConnectionAccessLevel.ADMIN, Set.of(), 1L, Instant.now()));

        RepositoryConnectionException unknownStatus = assertThrows(RepositoryConnectionException.class, () ->
                queryService.getDetail(new RepositoryConnectionDetailQuery(actor, REPO_ID, "corr-4")));
        assertEquals(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE, unknownStatus.getError());

        when(readAuthority.readSnapshot(actor, "corr-5"))
                .thenThrow(new RepositoryConnectionException(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE));
        RepositoryConnectionException s01Down = assertThrows(RepositoryConnectionException.class, () ->
                queryService.getDetail(new RepositoryConnectionDetailQuery(actor, REPO_ID, "corr-5")));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE, s01Down.getError());

        when(readAuthority.readSnapshot(actor, "corr-6"))
                .thenThrow(new RepositoryConnectionException(RepositoryConnectionError.WORKSPACE_NOT_FOUND));
        RepositoryConnectionException noTenant = assertThrows(RepositoryConnectionException.class, () ->
                queryService.getDetail(new RepositoryConnectionDetailQuery(actor, REPO_ID, "corr-6")));
        assertEquals(RepositoryConnectionError.REPOSITORY_NOT_FOUND, noTenant.getError());
    }

    private static RepositoryConnectionDetailRecord sampleRecord(String status) {
        Instant now = Instant.now();
        return new RepositoryConnectionDetailRecord(
                REPO_ID, WORKSPACE, GITHUB_ID, "987654", "acme/payment-api", "main",
                status, "v1:12:4", null, null, now, now);
    }
}
