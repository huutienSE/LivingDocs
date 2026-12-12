package com.livingdocs.repository;

import com.livingdocs.config.RepositoryConnectionProperties;
import com.livingdocs.exception.GitHubAuthorizationException;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.GitHubAuthorizationDeadline;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryConnectionStatus;
import com.livingdocs.model.RepositoryDisconnectOutcome;
import com.livingdocs.model.RepositoryDisconnectResult;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Atomic, tenant-scoped PostgreSQL store for API-050 controlled repository disconnection.
 * Enforces canonical lock order (github_connections FOR NO KEY UPDATE -> repository_connections FOR UPDATE),
 * relies on V7/V8 triggers for config/binding revision advancement and V13 trigger for active-only webhook directory,
 * and records an append-only REPOSITORY_DISCONNECT audit row.
 */
@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class JpaRepositoryDisconnectionStore implements RepositoryDisconnectionStore {

    private static final String ACTION_REPOSITORY_DISCONNECT = "REPOSITORY_DISCONNECT";
    private static final String OUTCOME_DISCONNECTED = "DISCONNECTED";
    private static final Set<String> DISCONNECTABLE_STATUSES = Set.of(
            RepositoryConnectionStatus.ACTIVE,
            RepositoryConnectionStatus.INACTIVE,
            RepositoryConnectionStatus.REAUTHORIZATION_REQUIRED);

    private final EntityManager entityManager;
    private final PlatformTransactionManager transactionManager;
    private final RepositoryConnectionProperties properties;

    @Override
    public Optional<ConnectionScope> findScope(UUID tenantId, UUID repositoryConnectionId) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(repositoryConnectionId, "repositoryConnectionId");
        GitHubAuthorizationDeadline.check();

        var tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        tx.setReadOnly(true);
        tx.setTimeout(Math.max(1, properties.getDbTransactionTimeoutSeconds()));

        try {
            return tx.execute(status -> {
                bindTenant(tenantId, "1500ms", null);
                var rows = entityManager.createNativeQuery("""
                        SELECT workspace_id, status
                        FROM repository.repository_connections
                        WHERE tenant_id = :tenant
                          AND repository_connection_id = :id
                          AND status <> 'DELETED'
                        """)
                        .setParameter("tenant", tenantId)
                        .setParameter("id", repositoryConnectionId)
                        .getResultList();
                if (rows.isEmpty()) {
                    return Optional.empty();
                }
                Object[] row = (Object[]) rows.getFirst();
                return Optional.of(new ConnectionScope((UUID) row[0], (String) row[1]));
            });
        } catch (RepositoryConnectionException expected) {
            throw expected;
        } catch (GitHubAuthorizationException deadlineFailure) {
            throw new RepositoryConnectionException(
                    RepositoryConnectionError.fromAuthorizationError(deadlineFailure.getError()));
        } catch (DataAccessException | TransactionException | PersistenceException dbFailure) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        } catch (RuntimeException unexpected) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }
    }

    @Override
    public RepositoryDisconnectResult disconnect(
            UUID tenantId,
            UUID workspaceId,
            UUID repositoryConnectionId,
            UUID actorIdentityId,
            String reason,
            String correlationId) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(workspaceId, "workspaceId");
        Objects.requireNonNull(repositoryConnectionId, "repositoryConnectionId");
        Objects.requireNonNull(actorIdentityId, "actorIdentityId");

        GitHubAuthorizationDeadline.check();
        var tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.setTimeout(Math.max(1, properties.getDbTransactionTimeoutSeconds()));

        try {
            return tx.execute(status -> executeAtomicDisconnect(
                    tenantId, workspaceId, repositoryConnectionId, actorIdentityId, reason, correlationId));
        } catch (RepositoryConnectionException expected) {
            throw expected;
        } catch (GitHubAuthorizationException deadlineFailure) {
            throw new RepositoryConnectionException(
                    RepositoryConnectionError.fromAuthorizationError(deadlineFailure.getError()));
        } catch (DataAccessException | TransactionException | PersistenceException dbFailure) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        } catch (RuntimeException unexpected) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }
    }

    private RepositoryDisconnectResult executeAtomicDisconnect(
            UUID tenantId,
            UUID workspaceId,
            UUID repositoryConnectionId,
            UUID actorIdentityId,
            String reason,
            String correlationId) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void beforeCommit(boolean readOnly) {
                GitHubAuthorizationDeadline.check();
            }
        });
        GitHubAuthorizationDeadline.check();
        bindTenant(tenantId, "2500ms", "1000ms");

        if (correlationId == null || correlationId.isBlank() || correlationId.length() > 64) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }

        var parentRows = entityManager.createNativeQuery("""
                SELECT github_connection_id
                FROM repository.repository_connections
                WHERE tenant_id = :tenant
                  AND repository_connection_id = :id
                  AND workspace_id = :workspace
                """)
                .setParameter("tenant", tenantId)
                .setParameter("id", repositoryConnectionId)
                .setParameter("workspace", workspaceId)
                .getResultList();
        if (parentRows.isEmpty()) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_NOT_FOUND);
        }
        UUID githubConnectionId = (UUID) parentRows.getFirst();

        // Canonical lock order: github_connections (FOR NO KEY UPDATE so sibling repos don't block) -> repository_connections (FOR UPDATE)
        var lockedGithubRows = entityManager.createNativeQuery("""
                SELECT external_installation_ref
                FROM repository.github_connections
                WHERE tenant_id = :tenant
                  AND github_connection_id = :github
                FOR NO KEY UPDATE
                """)
                .setParameter("tenant", tenantId)
                .setParameter("github", githubConnectionId)
                .getResultList();
        if (lockedGithubRows.isEmpty()) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }
        String installationRef = (String) lockedGithubRows.getFirst();

        var lockedRepoRows = entityManager.createNativeQuery("""
                SELECT r.workspace_id,
                       r.github_connection_id,
                       r.external_repo_id,
                       r.repository_full_name,
                       r.status,
                       concat('v1:', r.config_revision, ':', g.config_revision),
                       case when r.binding_parent_revision = g.config_revision then r.binding_revision else 0 end,
                       r.disconnected_at,
                       r.disconnect_reason,
                       r.updated_at
                FROM repository.repository_connections r
                JOIN repository.github_connections g
                  ON g.tenant_id = r.tenant_id AND g.github_connection_id = r.github_connection_id
                WHERE r.tenant_id = :tenant
                  AND r.repository_connection_id = :id
                FOR UPDATE OF r
                """)
                .setParameter("tenant", tenantId)
                .setParameter("id", repositoryConnectionId)
                .getResultList();
        if (lockedRepoRows.isEmpty()) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_NOT_FOUND);
        }
        Object[] before = (Object[]) lockedRepoRows.getFirst();
        UUID lockedWorkspaceId = (UUID) before[0];
        UUID lockedGithubId = (UUID) before[1];
        if (!workspaceId.equals(lockedWorkspaceId) || !githubConnectionId.equals(lockedGithubId)) {
            throw new RepositoryConnectionException(RepositoryConnectionError.CONFIG_CHANGED);
        }

        String externalRepoId = (String) before[2];
        String repositoryFullName = (String) before[3];
        String currentStatus = (String) before[4];
        String configRevisionBefore = (String) before[5];
        long bindingRevisionBefore = ((Number) before[6]).longValue();
        Instant existingDisconnectedAt = toInstant(before[7]);
        String existingReason = (String) before[8];
        Instant existingUpdatedAt = toInstant(before[9]);

        if (RepositoryConnectionStatus.DELETED.equals(currentStatus)) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_NOT_FOUND);
        }
        if (RepositoryConnectionStatus.DISCONNECTED.equals(currentStatus)) {
            return new RepositoryDisconnectResult(
                    repositoryConnectionId,
                    workspaceId,
                    githubConnectionId,
                    externalRepoId,
                    repositoryFullName,
                    RepositoryConnectionStatus.DISCONNECTED,
                    configRevisionBefore,
                    bindingRevisionBefore,
                    existingDisconnectedAt,
                    existingReason,
                    existingUpdatedAt,
                    RepositoryDisconnectOutcome.ALREADY_DISCONNECTED);
        }
        if (!DISCONNECTABLE_STATUSES.contains(currentStatus)) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }

        GitHubAuthorizationDeadline.check();
        var updatedRows = entityManager.createNativeQuery("""
                UPDATE repository.repository_connections r
                SET status = 'DISCONNECTED',
                    disconnected_at = CURRENT_TIMESTAMP,
                    disconnect_reason = :reason,
                    updated_at = CURRENT_TIMESTAMP
                FROM repository.github_connections g
                WHERE r.tenant_id = :tenant
                  AND r.repository_connection_id = :id
                  AND r.workspace_id = :workspace
                  AND g.tenant_id = r.tenant_id
                  AND g.github_connection_id = r.github_connection_id
                RETURNING concat('v1:', r.config_revision, ':', g.config_revision),
                          case when r.binding_parent_revision = g.config_revision then r.binding_revision else 0 end,
                          r.disconnected_at,
                          r.updated_at
                """)
                .setParameter("reason", reason)
                .setParameter("tenant", tenantId)
                .setParameter("id", repositoryConnectionId)
                .setParameter("workspace", workspaceId)
                .getResultList();
        if (updatedRows.isEmpty()) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }
        Object[] after = (Object[]) updatedRows.getFirst();
        String configRevisionAfter = (String) after[0];
        long bindingRevisionAfter = ((Number) after[1]).longValue();
        Instant disconnectedAt = toInstant(after[2]);
        Instant updatedAt = toInstant(after[3]);

        entityManager.createNativeQuery("""
                INSERT INTO repository.repository_connection_audits (
                    tenant_id, workspace_id, actor_identity_id, action,
                    github_connection_id, repository_connection_id,
                    external_installation_ref, external_repo_id,
                    outcome, correlation_id,
                    config_revision_before, config_revision_after,
                    status_before, status_after, reason)
                VALUES (
                    :tenant, :workspace, :actor, :action,
                    :github, :repo,
                    :installation, :externalRepo,
                    :outcome, :correlation,
                    :revBefore, :revAfter,
                    :statusBefore, :statusAfter, :reason)
                """)
                .setParameter("tenant", tenantId)
                .setParameter("workspace", workspaceId)
                .setParameter("actor", actorIdentityId)
                .setParameter("action", ACTION_REPOSITORY_DISCONNECT)
                .setParameter("github", githubConnectionId)
                .setParameter("repo", repositoryConnectionId)
                .setParameter("installation", installationRef)
                .setParameter("externalRepo", externalRepoId)
                .setParameter("outcome", OUTCOME_DISCONNECTED)
                .setParameter("correlation", correlationId)
                .setParameter("revBefore", configRevisionBefore)
                .setParameter("revAfter", configRevisionAfter)
                .setParameter("statusBefore", currentStatus)
                .setParameter("statusAfter", RepositoryConnectionStatus.DISCONNECTED)
                .setParameter("reason", reason)
                .executeUpdate();

        GitHubAuthorizationDeadline.check();
        return new RepositoryDisconnectResult(
                repositoryConnectionId,
                workspaceId,
                githubConnectionId,
                externalRepoId,
                repositoryFullName,
                RepositoryConnectionStatus.DISCONNECTED,
                configRevisionAfter,
                bindingRevisionAfter,
                disconnectedAt,
                reason,
                updatedAt,
                RepositoryDisconnectOutcome.DISCONNECTED);
    }

    private void bindTenant(UUID tenantId, String statementTimeout, String lockTimeout) {
        entityManager.createNativeQuery("SELECT set_config('app.tenant_id', :tenant, true)")
                .setParameter("tenant", tenantId.toString())
                .getSingleResult();
        entityManager.createNativeQuery("SELECT set_config('statement_timeout', :timeout, true)")
                .setParameter("timeout", statementTimeout)
                .getSingleResult();
        if (lockTimeout != null) {
            entityManager.createNativeQuery("SELECT set_config('lock_timeout', :lockTimeout, true)")
                    .setParameter("lockTimeout", lockTimeout)
                    .getSingleResult();
        }
    }

    private static Instant toInstant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof java.time.OffsetDateTime odt) {
            return odt.toInstant();
        }
        throw new IllegalStateException("Unsupported timestamp type: " + value.getClass().getName());
    }
}
