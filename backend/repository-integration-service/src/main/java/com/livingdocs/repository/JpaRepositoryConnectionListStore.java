package com.livingdocs.repository;

import com.livingdocs.config.RepositoryConnectionListProperties;
import com.livingdocs.entity.RepositoryConnectionEntity;
import com.livingdocs.exception.GitHubAuthorizationException;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.GitHubAuthorizationDeadline;
import com.livingdocs.model.RepositoryConnectionAccessLevel;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryConnectionListRecord;
import com.livingdocs.model.RepositoryConnectionListResult;
import com.livingdocs.model.RepositoryConnectionStatus;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Read-only, tenant-scoped PostgreSQL store for API-048 (D03, D04, D06).
 * Executes exact COUNT(*) and PAGE queries inside a single REPEATABLE READ snapshot with DB-side statement_timeout.
 */
@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class JpaRepositoryConnectionListStore implements RepositoryConnectionListStore {

    private static final Logger log = LoggerFactory.getLogger(JpaRepositoryConnectionListStore.class);

    private final RepositoryConnectionRepository repositoryConnections;
    private final EntityManager entityManager;
    private final PlatformTransactionManager transactionManager;
    private final RepositoryConnectionListProperties listProperties;
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    @Override
    public RepositoryConnectionListResult findPage(
            UUID tenantId,
            UUID workspaceId,
            RepositoryConnectionAccessLevel accessLevel,
            Set<UUID> authorizedRepositoryIds,
            int page,
            int size) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(workspaceId, "workspaceId");
        Objects.requireNonNull(accessLevel, "accessLevel");
        if (page < 0 || size < 1) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }
        Set<UUID> scopeIds = authorizedRepositoryIds == null ? Set.of() : authorizedRepositoryIds;
        if (accessLevel == RepositoryConnectionAccessLevel.CONSUMER && scopeIds.isEmpty()) {
            return new RepositoryConnectionListResult(accessLevel, List.of(), page, size, 0L);
        }

        long dbBudgetNanos;
        try {
            // [Reused: GitHubAuthorizationDeadline.bound] Never exceed remaining HTTP request deadline
            dbBudgetNanos = GitHubAuthorizationDeadline.bound(listProperties.getDbQueryBudget());
        } catch (GitHubAuthorizationException expired) {
            incrementTimeoutMetric(accessLevel);
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }
        if (dbBudgetNanos <= 0L) {
            incrementTimeoutMetric(accessLevel);
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }
        long dbDeadlineNanos = System.nanoTime() + dbBudgetNanos;

        var tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        tx.setReadOnly(true);
        tx.setTimeout(Math.max(1, (int) Math.ceil(dbBudgetNanos / 1_000_000_000.0)));

        try {
            return tx.execute(status -> executeSnapshotRead(
                    tenantId, workspaceId, accessLevel, scopeIds, page, size, dbDeadlineNanos));
        } catch (RepositoryConnectionException expected) {
            throw expected;
        } catch (GitHubAuthorizationException expired) {
            incrementTimeoutMetric(accessLevel);
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        } catch (DataAccessException | TransactionException | PersistenceException dbFailure) {
            if (isQueryTimeout(dbFailure)) {
                incrementTimeoutMetric(accessLevel);
            }
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        } catch (RuntimeException unexpected) {
            if (isQueryTimeout(unexpected)) {
                incrementTimeoutMetric(accessLevel);
            }
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }
    }

    private RepositoryConnectionListResult executeSnapshotRead(
            UUID tenantId,
            UUID workspaceId,
            RepositoryConnectionAccessLevel accessLevel,
            Set<UUID> scopeIds,
            int page,
            int size,
            long dbDeadlineNanos) {
        // [Reused: repository_connections_tenant_isolation RLS] Bind tenant context for this transaction
        entityManager.createNativeQuery("select set_config('app.tenant_id', :tenant, true)")
                .setParameter("tenant", tenantId.toString())
                .getSingleResult();

        applyRemainingStatementTimeout(dbDeadlineNanos, accessLevel);

        long countStart = System.nanoTime();
        long totalElements = accessLevel == RepositoryConnectionAccessLevel.ADMIN
                ? repositoryConnections.countNonDeletedByTenantAndWorkspace(tenantId, workspaceId)
                : repositoryConnections.countConsumerUsableByTenantAndWorkspaceAndIds(tenantId, workspaceId, scopeIds);
        recordDuration("api048.db.count.duration", accessLevel, System.nanoTime() - countStart);

        long offset = (long) page * size;
        if (totalElements == 0L || offset >= totalElements) {
            return new RepositoryConnectionListResult(accessLevel, List.of(), page, size, totalElements);
        }

        applyRemainingStatementTimeout(dbDeadlineNanos, accessLevel);

        long pageStart = System.nanoTime();
        List<RepositoryConnectionEntity> entities = accessLevel == RepositoryConnectionAccessLevel.ADMIN
                ? repositoryConnections.findNonDeletedPageByTenantAndWorkspace(tenantId, workspaceId, size, offset)
                : repositoryConnections.findConsumerUsablePageByTenantAndWorkspaceAndIds(
                        tenantId, workspaceId, scopeIds, size, offset);
        recordDuration("api048.db.page.duration", accessLevel, System.nanoTime() - pageStart);

        List<RepositoryConnectionListRecord> records = entities.stream()
                .map(entity -> {
                    String status = entity.getStatus();
                    boolean validStatus = accessLevel == RepositoryConnectionAccessLevel.ADMIN
                            ? RepositoryConnectionStatus.isAdminVisible(status)
                            : RepositoryConnectionStatus.isConsumerUsable(status);
                    if (!validStatus) {
                        log.warn("Encountered non-canonical or disallowed repository connection status during API-048 read (accessLevel={})",
                                accessLevel);
                        throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
                    }
                    return new RepositoryConnectionListRecord(
                            entity.getRepositoryConnectionId(),
                            entity.getGithubConnectionId(),
                            entity.getExternalRepoId(),
                            entity.getRepositoryFullName(),
                            entity.getDefaultBranch(),
                            status,
                            entity.getCreatedAt(),
                            entity.getUpdatedAt());
                })
                .toList();

        return new RepositoryConnectionListResult(accessLevel, records, page, size, totalElements);
    }

    private void applyRemainingStatementTimeout(long dbDeadlineNanos, RepositoryConnectionAccessLevel accessLevel) {
        long remainingMs = TimeUnit.NANOSECONDS.toMillis(dbDeadlineNanos - System.nanoTime());
        if (remainingMs <= 0L) {
            incrementTimeoutMetric(accessLevel);
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }
        entityManager.createNativeQuery("select set_config('statement_timeout', :timeout, true)")
                .setParameter("timeout", remainingMs + "ms")
                .getSingleResult();
    }

    private void recordDuration(String meterName, RepositoryConnectionAccessLevel accessLevel, long nanos) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry != null) {
            registry.timer(meterName, "actor_kind", accessLevel.name())
                    .record(Math.max(0L, nanos), TimeUnit.NANOSECONDS);
        }
    }

    private void incrementTimeoutMetric(RepositoryConnectionAccessLevel accessLevel) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry != null) {
            registry.counter("api048.db.timeouts", "actor_kind", accessLevel.name()).increment();
        }
    }

    private static boolean isQueryTimeout(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sqlEx && "57014".equals(sqlEx.getSQLState())) {
                return true;
            }
        }
        return false;
    }
}
