package com.livingdocs.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.livingdocs.RepositoryIntegrationServiceApplication;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.model.RepositoryConnectCommand;
import com.livingdocs.model.RepositoryConnectOutcome;
import com.livingdocs.model.RepositoryConnectResult;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.S01RepositoryConnectAuthorization;
import com.livingdocs.model.VerifiedRepositoryEvidence;
import com.livingdocs.repository.RepositoryConnectionStore;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;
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
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Public RepositoryConnectionService seam tests verifying D06 ordering across S01, GitHub and Store. */
@SpringBootTest(
        classes = RepositoryIntegrationServiceApplication.class,
        properties = "spring.config.import=")
@ActiveProfiles("db")
class RepositoryConnectionServiceTests {

    private static final UUID ACTOR = UUID.fromString("15230000-0000-4000-8000-000000000001");
    private static final UUID WORKSPACE = UUID.fromString("15230000-0000-4000-8000-000000000002");
    private static final UUID TENANT = UUID.fromString("15230000-0000-4000-8000-000000000003");
    private static final UUID CONTEXT_ID = UUID.fromString("15230000-0000-4000-8000-000000000004");

    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_liv152_svc")
                    .withUsername("postgres").withPassword("test-only");

    static {
        if (DATABASE != null) {
            DATABASE.start();
            try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), "postgres", "test-only");
                 var statement = connection.createStatement()) {
                statement.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                statement.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                statement.execute("GRANT CONNECT ON DATABASE s02_liv152_svc TO ld_s02_migrator, ld_s02_app");
                statement.execute("CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator");
                statement.execute("GRANT USAGE ON SCHEMA repository TO ld_s02_app");
            } catch (SQLException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    @Autowired
    private RepositoryConnectionService service;

    @MockitoBean
    private S01RepositoryConnectAuthority authority;

    @MockitoBean
    private GitHubRepositoryEvidenceVerifier verifier;

    @MockitoBean
    private RepositoryConnectionStore store;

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
        Mockito.reset(authority, verifier, store);
    }

    @Test
    void s01FailureStopsBeforeGitHubVerificationAndPersistence() {
        when(authority.authorize(any(), eq(WORKSPACE), eq("corr-s01-fail")))
                .thenThrow(new RepositoryConnectionException(RepositoryConnectionError.FORBIDDEN_SCOPE));

        var ex = assertThrows(RepositoryConnectionException.class, () -> service.connect(command("corr-s01-fail")));

        assertEquals(RepositoryConnectionError.FORBIDDEN_SCOPE, ex.getError());
        verifyNoInteractions(verifier, store);
    }

    @Test
    void githubVerificationFailureStopsBeforePersistence() {
        when(authority.authorize(any(), eq(WORKSPACE), eq("corr-gh-fail")))
                .thenReturn(new S01RepositoryConnectAuthorization(ACTOR, TENANT, WORKSPACE, 4L, UUID.randomUUID(), Instant.now()));
        when(verifier.verify(any(), eq(TENANT), eq(WORKSPACE), eq(CONTEXT_ID), eq("183597993"), eq(1),
                eq("1463763176"), eq(1), eq("corr-gh-fail")))
                .thenThrow(new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_SELECTION_CHANGED));

        var ex = assertThrows(RepositoryConnectionException.class, () -> service.connect(command("corr-gh-fail")));

        assertEquals(RepositoryConnectionError.REPOSITORY_SELECTION_CHANGED, ex.getError());
        verifyNoInteractions(store);
    }

    @Test
    void connectExecutesS01ThenGitHubThenPersistenceInOrder() {
        var authz = new S01RepositoryConnectAuthorization(ACTOR, TENANT, WORKSPACE, 4L, UUID.randomUUID(), Instant.now());
        var evidence = new VerifiedRepositoryEvidence(CONTEXT_ID, 2L, "151", "cfg-v1",
                Instant.now().plusSeconds(600), "183597993", "fixture.pem",
                "1463763176", "livingdocs-org/livingdocs-core", "main");
        var expected = new RepositoryConnectResult(UUID.randomUUID(), WORKSPACE, UUID.randomUUID(),
                "1463763176", "livingdocs-org/livingdocs-core", "main", "ACTIVE",
                Instant.now(), Instant.now(), RepositoryConnectOutcome.CREATED);

        when(authority.authorize(any(), eq(WORKSPACE), eq("corr-ok"))).thenReturn(authz);
        when(verifier.verify(any(), eq(TENANT), eq(WORKSPACE), eq(CONTEXT_ID), eq("183597993"), eq(1),
                eq("1463763176"), eq(1), eq("corr-ok"))).thenReturn(evidence);
        when(store.persistVerifiedConnection(TENANT, WORKSPACE, ACTOR, evidence, "corr-ok")).thenReturn(expected);

        RepositoryConnectResult actual = service.connect(command("corr-ok"));

        assertSame(expected, actual);
        InOrder order = inOrder(authority, verifier, store);
        order.verify(authority).authorize(any(), eq(WORKSPACE), eq("corr-ok"));
        order.verify(verifier).verify(any(), eq(TENANT), eq(WORKSPACE), eq(CONTEXT_ID), eq("183597993"), eq(1),
                eq("1463763176"), eq(1), eq("corr-ok"));
        order.verify(store).persistVerifiedConnection(TENANT, WORKSPACE, ACTOR, evidence, "corr-ok");
    }

    private static RepositoryConnectCommand command(String correlationId) {
        return new RepositoryConnectCommand(
                new GitHubAuthorizationUser(ACTOR, "fixture-user-jwt"),
                WORKSPACE, CONTEXT_ID, "183597993", 1, "1463763176", 1, correlationId);
    }
}
