package com.livingdocs.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.livingdocs.RepositoryIntegrationServiceApplication;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.model.RepositoryConnectionAccessLevel;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryConnectionListQuery;
import com.livingdocs.model.RepositoryConnectionListRecord;
import com.livingdocs.model.RepositoryConnectionListResult;
import com.livingdocs.model.RepositoryConnectionReadAuthorization;
import com.livingdocs.model.RepositoryConnectionStatus;
import com.livingdocs.repository.RepositoryConnectionListStore;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Spec-driven Test-First suite for RepositoryConnectionQueryService orchestration and bounded metrics. */
@SpringBootTest(
        classes = RepositoryIntegrationServiceApplication.class,
        properties = "spring.config.import=")
@ActiveProfiles("db")
class RepositoryConnectionQueryServiceTests {

    private static final UUID ACTOR = UUID.fromString("15320000-0000-4000-8000-000000000001");
    private static final UUID WORKSPACE = UUID.fromString("15320000-0000-4000-8000-000000000002");
    private static final UUID TENANT = UUID.fromString("15320000-0000-4000-8000-000000000003");
    private static final UUID REPO_ID = UUID.fromString("15320000-0000-4000-8000-000000000004");

    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_liv153_svc")
                    .withUsername("postgres").withPassword("test-only");

    static {
        if (DATABASE != null) {
            DATABASE.start();
            try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), "postgres", "test-only");
                 var statement = connection.createStatement()) {
                statement.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                statement.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                statement.execute("GRANT CONNECT ON DATABASE s02_liv153_svc TO ld_s02_migrator, ld_s02_app");
                statement.execute("CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator");
                statement.execute("GRANT USAGE ON SCHEMA repository TO ld_s02_app");
            } catch (SQLException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    @Autowired
    private RepositoryConnectionQueryService queryService;

    @Autowired
    private MeterRegistry meterRegistry;

    @MockitoBean
    private S01RepositoryConnectionReadAuthority readAuthority;

    @MockitoBean
    private RepositoryConnectionListStore listStore;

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

    @BeforeEach
    void resetMocks() {
        Mockito.reset(readAuthority, listStore);
    }

    @Test
    void s01FailureStopsBeforeStoreAndRecordsBoundedOutcome() {
        when(readAuthority.authorizeRead(any(), eq(WORKSPACE), eq("corr-s01-404")))
                .thenThrow(new RepositoryConnectionException(RepositoryConnectionError.WORKSPACE_NOT_FOUND));

        var ex = assertThrows(RepositoryConnectionException.class,
                () -> queryService.list(query(0, 20, true, "corr-s01-404")));

        assertEquals(RepositoryConnectionError.WORKSPACE_NOT_FOUND, ex.getError());
        verifyNoInteractions(listStore);
    }

    @Test
    void consumerWithEmptyRepositoryIdsShortCircuitsWithoutTouchingStore() {
        when(readAuthority.authorizeRead(any(), eq(WORKSPACE), eq("corr-empty-scope")))
                .thenReturn(new RepositoryConnectionReadAuthorization(
                        ACTOR, TENANT, WORKSPACE, RepositoryConnectionAccessLevel.CONSUMER,
                        Set.of(), 9L, Instant.now()));

        RepositoryConnectionListResult result = queryService.list(query(1, 25, false, "corr-empty-scope"));

        assertEquals(RepositoryConnectionAccessLevel.CONSUMER, result.getAccessLevel());
        assertTrue(result.getItems().isEmpty());
        assertEquals(1, result.getPage());
        assertEquals(25, result.getSize());
        assertEquals(0L, result.getTotalElements());
        verifyNoInteractions(listStore);
    }

    @Test
    void authorizedQueryCallsS01OutsideTransactionThenStoreAndRecordsBoundedTags() {
        AtomicBoolean txActiveInS01 = new AtomicBoolean(false);
        var authz = new RepositoryConnectionReadAuthorization(
                ACTOR, TENANT, WORKSPACE, RepositoryConnectionAccessLevel.CONSUMER,
                Set.of(REPO_ID), 12L, Instant.now());
        var expected = new RepositoryConnectionListResult(
                RepositoryConnectionAccessLevel.CONSUMER,
                List.of(new RepositoryConnectionListRecord(
                        REPO_ID, UUID.randomUUID(), "1463763176", "org/repo", "main",
                        RepositoryConnectionStatus.ACTIVE, Instant.now(), Instant.now())),
                0, 20, 1L);

        when(readAuthority.authorizeRead(any(), eq(WORKSPACE), eq("corr-ok"))).thenAnswer(inv -> {
            txActiveInS01.set(TransactionSynchronizationManager.isActualTransactionActive());
            return authz;
        });
        when(listStore.findPage(TENANT, WORKSPACE, RepositoryConnectionAccessLevel.CONSUMER, Set.of(REPO_ID), 0, 20))
                .thenReturn(expected);

        RepositoryConnectionListResult actual = queryService.list(query(0, 20, true, "corr-ok"));

        assertSame(expected, actual);
        assertFalse(txActiveInS01.get());
        InOrder order = inOrder(readAuthority, listStore);
        order.verify(readAuthority).authorizeRead(any(), eq(WORKSPACE), eq("corr-ok"));
        order.verify(listStore).findPage(TENANT, WORKSPACE, RepositoryConnectionAccessLevel.CONSUMER, Set.of(REPO_ID), 0, 20);

        var requestMeters = meterRegistry.find("api048.requests").meters();
        assertFalse(requestMeters.isEmpty());
        for (var meter : requestMeters) {
            assertNull(meter.getId().getTag("tenantId"));
            assertNull(meter.getId().getTag("workspaceId"));
            assertNull(meter.getId().getTag("repositoryConnectionId"));
            assertNull(meter.getId().getTag("repositoryFullName"));
        }
        assertFalse(meterRegistry.find("api048.page.size").meters().isEmpty());
    }

    @Test
    void storeFailurePropagates503RepositoryPersistenceUnavailable() {
        var authz = new RepositoryConnectionReadAuthorization(
                ACTOR, TENANT, WORKSPACE, RepositoryConnectionAccessLevel.ADMIN,
                Set.of(), 15L, Instant.now());
        when(readAuthority.authorizeRead(any(), eq(WORKSPACE), eq("corr-db-fail"))).thenReturn(authz);
        when(listStore.findPage(TENANT, WORKSPACE, RepositoryConnectionAccessLevel.ADMIN, Set.of(), 0, 20))
                .thenThrow(new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE));

        var ex = assertThrows(RepositoryConnectionException.class,
                () -> queryService.list(query(0, 20, true, "corr-db-fail")));

        assertEquals(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE, ex.getError());
    }

    private static RepositoryConnectionListQuery query(int page, int size, boolean defaultSizeUsed, String corr) {
        return new RepositoryConnectionListQuery(
                new GitHubAuthorizationUser(ACTOR, "fixture-user-jwt"),
                WORKSPACE, page, size, defaultSizeUsed, corr);
    }
}
