package com.livingdocs.repository;

import com.livingdocs.config.RepositoryConnectionListProperties;
import com.livingdocs.exception.GitHubAuthorizationException;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.GitHubAuthorizationDeadline;
import com.livingdocs.model.RepositoryConnectionDetailRecord;
import com.livingdocs.model.RepositoryConnectionError;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Read-only, tenant-scoped PostgreSQL store for API-049.
 * Runs in REPEATABLE READ under app.tenant_id RLS with bounded statement_timeout and never reads credential_ref.
 */
@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class JpaRepositoryConnectionDetailStore implements RepositoryConnectionDetailStore {

    private final EntityManager entityManager;
    private final PlatformTransactionManager transactionManager;
    private final RepositoryConnectionListProperties listProperties;

    @Override
    public Optional<RepositoryConnectionDetailRecord> findById(UUID tenantId, UUID repositoryConnectionId) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(repositoryConnectionId, "repositoryConnectionId");

        long dbBudgetNanos;
        try {
            dbBudgetNanos = GitHubAuthorizationDeadline.bound(listProperties.getDbQueryBudget());
        } catch (GitHubAuthorizationException expired) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }
        if (dbBudgetNanos <= 0L) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }

        var tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        tx.setReadOnly(true);
        tx.setTimeout(Math.max(1, (int) Math.ceil(dbBudgetNanos / 1_000_000_000.0)));

        try {
            return tx.execute(status -> {
                // [Reused: repository_connections_tenant_isolation RLS] Bind tenant context for this transaction
                entityManager.createNativeQuery("select set_config('app.tenant_id', :tenant, true)")
                        .setParameter("tenant", tenantId.toString())
                        .getSingleResult();
                long timeoutMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(dbBudgetNanos));
                entityManager.createNativeQuery("select set_config('statement_timeout', :timeout, true)")
                        .setParameter("timeout", timeoutMs + "ms")
                        .getSingleResult();

                var rows = entityManager.createNativeQuery("""
                        SELECT r.repository_connection_id,
                               r.workspace_id,
                               r.github_connection_id,
                               r.external_repo_id,
                               r.repository_full_name,
                               r.default_branch,
                               r.status,
                               concat('v1:', r.config_revision, ':', g.config_revision),
                               r.disconnected_at,
                               r.disconnect_reason,
                               r.created_at,
                               r.updated_at
                        FROM repository.repository_connections r
                        JOIN repository.github_connections g
                          ON g.tenant_id = r.tenant_id
                         AND g.github_connection_id = r.github_connection_id
                        WHERE r.tenant_id = :tenant
                          AND r.repository_connection_id = :id
                          AND r.status <> 'DELETED'
                        """)
                        .setParameter("tenant", tenantId)
                        .setParameter("id", repositoryConnectionId)
                        .getResultList();
                if (rows.isEmpty()) {
                    return Optional.empty();
                }
                Object[] row = (Object[]) rows.getFirst();
                return Optional.of(new RepositoryConnectionDetailRecord(
                        (UUID) row[0],
                        (UUID) row[1],
                        (UUID) row[2],
                        (String) row[3],
                        (String) row[4],
                        (String) row[5],
                        (String) row[6],
                        (String) row[7],
                        toInstant(row[8]),
                        (String) row[9],
                        toInstant(row[10]),
                        toInstant(row[11])));
            });
        } catch (RepositoryConnectionException expected) {
            throw expected;
        } catch (GitHubAuthorizationException | DataAccessException | TransactionException | PersistenceException failure) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        } catch (RuntimeException unexpected) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }
    }

    private static Instant toInstant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof Timestamp ts) {
            return ts.toInstant();
        }
        if (value instanceof java.time.OffsetDateTime odt) {
            return odt.toInstant();
        }
        throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
    }
}
