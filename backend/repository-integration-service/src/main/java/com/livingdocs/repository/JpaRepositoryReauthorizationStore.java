package com.livingdocs.repository;

import com.livingdocs.config.RepositoryConnectionProperties;
import com.livingdocs.exception.GitHubAuthorizationException;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.GitHubAuthorizationDeadline;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryConnectionStatus;
import com.livingdocs.model.RepositoryReauthorizeResult;
import com.livingdocs.model.VerifiedRepositoryEvidence;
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
 * Atomic, tenant-scoped PostgreSQL store for API-051 repository reauthorization.
 * Preserves canonical lock order (github_connections FOR NO KEY UPDATE -> repository_connections FOR UPDATE),
 * rolls back cleanly if authorization context consumption fails (preserving existing valid credentials),
 * relies on V7/V8 triggers for revision advancement and V13 trigger for active-only webhook directory,
 * and records an append-only REPOSITORY_REAUTHORIZE audit row.
 */
@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class JpaRepositoryReauthorizationStore implements RepositoryReauthorizationStore {

    private static final String ACTION_REPOSITORY_REAUTHORIZE = "REPOSITORY_REAUTHORIZE";
    private static final String OUTCOME_REAUTHORIZED = "REAUTHORIZED";
    private static final Set<String> REAUTHORIZABLE_STATUSES = Set.of(
            RepositoryConnectionStatus.ACTIVE,
            RepositoryConnectionStatus.INACTIVE,
            RepositoryConnectionStatus.REAUTHORIZATION_REQUIRED,
            RepositoryConnectionStatus.DISCONNECTED);

    private final GitHubAuthorizationContextRepository contexts;
    private final EntityManager entityManager;
    private final PlatformTransactionManager transactionManager;
    private final RepositoryConnectionProperties properties;

    @Override
    public Optional<ReauthorizationTarget> findTarget(UUID tenantId, UUID repositoryConnectionId) {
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
                        SELECT workspace_id, external_repo_id, status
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
                return Optional.of(new ReauthorizationTarget(
                        (UUID) row[0],
                        (String) row[1],
                        (String) row[2]));
            });
        } catch (RepositoryConnectionException expected) {
            throw expected;
        } catch (GitHubAuthorizationException | DataAccessException | TransactionException | PersistenceException failure) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        } catch (RuntimeException unexpected) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }
    }

    @Override
    public RepositoryReauthorizeResult reauthorize(
            UUID tenantId,
            UUID workspaceId,
            UUID repositoryConnectionId,
            UUID actorIdentityId,
            VerifiedRepositoryEvidence evidence,
            String correlationId) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(workspaceId, "workspaceId");
        Objects.requireNonNull(repositoryConnectionId, "repositoryConnectionId");
        Objects.requireNonNull(actorIdentityId, "actorIdentityId");
        Objects.requireNonNull(evidence, "evidence");

        GitHubAuthorizationDeadline.check();
        var tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.setTimeout(Math.max(1, properties.getDbTransactionTimeoutSeconds()));

        try {
            return tx.execute(status -> executeAtomicReauthorize(
                    tenantId, workspaceId, repositoryConnectionId, actorIdentityId, evidence, correlationId));
        } catch (RepositoryConnectionException expected) {
            throw expected;
        } catch (GitHubAuthorizationException | DataAccessException | TransactionException | PersistenceException failure) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        } catch (RuntimeException unexpected) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }
    }

    private RepositoryReauthorizeResult executeAtomicReauthorize(
            UUID tenantId,
            UUID workspaceId,
            UUID repositoryConnectionId,
            UUID actorIdentityId,
            VerifiedRepositoryEvidence evidence,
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

        // Step 1: Resolve/create target github_connections row and lock FOR NO KEY UPDATE before locking repository_connections
        UUID targetGithubId = resolveTargetGithubConnection(tenantId, evidence);
        var lockedTargetGh = entityManager.createNativeQuery("""
                SELECT external_installation_ref
                FROM repository.github_connections
                WHERE tenant_id = :tenant
                  AND github_connection_id = :github
                FOR NO KEY UPDATE
                """)
                .setParameter("tenant", tenantId)
                .setParameter("github", targetGithubId)
                .getResultList();
        if (lockedTargetGh.isEmpty()) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }
        entityManager.createNativeQuery("""
                UPDATE repository.github_connections
                SET status = 'CONNECTED',
                    credential_ref = :credentialRef,
                    connected_at = COALESCE(connected_at, CURRENT_TIMESTAMP),
                    updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant
                  AND github_connection_id = :github
                """)
                .setParameter("credentialRef", evidence.getCredentialRef())
                .setParameter("tenant", tenantId)
                .setParameter("github", targetGithubId)
                .executeUpdate();

        // Step 2: Lock repository_connections FOR UPDATE and capture pre-update state
        var lockedRepoRows = entityManager.createNativeQuery("""
                SELECT r.workspace_id,
                       r.external_repo_id,
                       r.status,
                       concat('v1:', r.config_revision, ':', g.config_revision)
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
        String externalRepoId = (String) before[1];
        String statusBefore = (String) before[2];
        String configRevisionBefore = (String) before[3];

        if (!workspaceId.equals(lockedWorkspaceId)) {
            throw new RepositoryConnectionException(RepositoryConnectionError.CONFIG_CHANGED);
        }
        if (RepositoryConnectionStatus.DELETED.equals(statusBefore)) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_NOT_FOUND);
        }
        if (!REAUTHORIZABLE_STATUSES.contains(statusBefore)) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }
        if (!externalRepoId.equals(evidence.getExternalRepoId())) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_IDENTITY_MISMATCH);
        }

        // Step 3: Consume single-use authorization context; failure rolls back entire TX preserving existing state
        consumeAuthorizationContext(tenantId, workspaceId, actorIdentityId, evidence);

        // Step 4: Force V7/V8 triggers to advance both revisions even on ACTIVE -> ACTIVE reauthorization
        GitHubAuthorizationDeadline.check();
        var updatedRows = entityManager.createNativeQuery("""
                UPDATE repository.repository_connections r
                SET github_connection_id = :github,
                    repository_full_name = :fullName,
                    default_branch = :defaultBranch,
                    status = 'ACTIVE',
                    disconnected_at = NULL,
                    disconnect_reason = NULL,
                    config_revision = NULL,
                    binding_revision = NULL,
                    updated_at = CURRENT_TIMESTAMP
                FROM repository.github_connections g
                WHERE r.tenant_id = :tenant
                  AND r.repository_connection_id = :id
                  AND r.workspace_id = :workspace
                  AND g.tenant_id = r.tenant_id
                  AND g.github_connection_id = :github
                RETURNING concat('v1:', r.config_revision, ':', g.config_revision),
                          case when r.binding_parent_revision = g.config_revision then r.binding_revision else 0 end,
                          r.updated_at
                """)
                .setParameter("github", targetGithubId)
                .setParameter("fullName", evidence.getRepositoryFullName())
                .setParameter("defaultBranch", evidence.getDefaultBranch())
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
        Instant updatedAt = toInstant(after[2]);

        // Step 5: Append-only audit entry (V14)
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
                    :statusBefore, :statusAfter, NULL)
                """)
                .setParameter("tenant", tenantId)
                .setParameter("workspace", workspaceId)
                .setParameter("actor", actorIdentityId)
                .setParameter("action", ACTION_REPOSITORY_REAUTHORIZE)
                .setParameter("github", targetGithubId)
                .setParameter("repo", repositoryConnectionId)
                .setParameter("installation", evidence.getInstallationId())
                .setParameter("externalRepo", externalRepoId)
                .setParameter("outcome", OUTCOME_REAUTHORIZED)
                .setParameter("correlation", correlationId)
                .setParameter("revBefore", configRevisionBefore)
                .setParameter("revAfter", configRevisionAfter)
                .setParameter("statusBefore", statusBefore)
                .setParameter("statusAfter", RepositoryConnectionStatus.ACTIVE)
                .executeUpdate();

        GitHubAuthorizationDeadline.check();
        return new RepositoryReauthorizeResult(
                repositoryConnectionId,
                workspaceId,
                targetGithubId,
                externalRepoId,
                evidence.getRepositoryFullName(),
                evidence.getDefaultBranch(),
                RepositoryConnectionStatus.ACTIVE,
                configRevisionAfter,
                bindingRevisionAfter,
                updatedAt);
    }

    private UUID resolveTargetGithubConnection(UUID tenantId, VerifiedRepositoryEvidence evidence) {
        Object id = entityManager.createNativeQuery("""
                INSERT INTO repository.github_connections (
                    github_connection_id, tenant_id, external_installation_ref,
                    credential_ref, status, connected_at, created_at, updated_at)
                VALUES (
                    :id, :tenant, :installation,
                    :credentialRef, 'CONNECTED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                ON CONFLICT (tenant_id, external_installation_ref) DO UPDATE
                SET updated_at = CURRENT_TIMESTAMP
                RETURNING github_connection_id
                """)
                .setParameter("id", UUID.randomUUID())
                .setParameter("tenant", tenantId)
                .setParameter("installation", evidence.getInstallationId())
                .setParameter("credentialRef", evidence.getCredentialRef())
                .getSingleResult();
        return (UUID) id;
    }

    private void consumeAuthorizationContext(
            UUID tenantId,
            UUID workspaceId,
            UUID actorIdentityId,
            VerifiedRepositoryEvidence evidence) {
        int updated = contexts.consume(
                evidence.getAuthorizationContextId(),
                tenantId,
                workspaceId,
                actorIdentityId,
                evidence.getAppId(),
                evidence.getAppConfigVersion(),
                evidence.getContextRowRevision());
        if (updated == 1) {
            return;
        }
        var latest = contexts.findByTenantIdAndActorIdentityIdAndContextId(
                tenantId, actorIdentityId, evidence.getAuthorizationContextId());
        if (latest.isPresent() && !Instant.now().isBefore(latest.get().getExpiresAt())) {
            throw new RepositoryConnectionException(RepositoryConnectionError.AUTHORIZATION_CONTEXT_EXPIRED);
        }
        throw new RepositoryConnectionException(RepositoryConnectionError.AUTHORIZATION_CONTEXT_CONSUMED);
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
