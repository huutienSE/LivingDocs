package com.livingdocs.repository;

import com.livingdocs.config.RepositoryConnectionProperties;
import com.livingdocs.entity.GithubConnectionEntity;
import com.livingdocs.entity.RepositoryConnectionAuditEntity;
import com.livingdocs.entity.RepositoryConnectionEntity;
import com.livingdocs.exception.GitHubAuthorizationException;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.GitHubAuthorizationDeadline;
import com.livingdocs.model.RepositoryConnectOutcome;
import com.livingdocs.model.RepositoryConnectResult;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.VerifiedRepositoryEvidence;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Objects;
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
 * Atomic, tenant-scoped PostgreSQL persistence and append-only audit store for API-047 (D04-D08).
 * Uses short REQUIRES_NEW transactions and bounded 23505 unique-violation race recovery.
 */
@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class JpaRepositoryConnectionStore implements RepositoryConnectionStore {

    private static final String ACTION_REPOSITORY_CONNECT = "REPOSITORY_CONNECT";
    private static final int MAX_UNIQUE_RACE_RETRIES = 2;

    private final GithubConnectionRepository githubConnections;
    private final RepositoryConnectionRepository repositoryConnections;
    private final GitHubAuthorizationContextRepository contexts;
    private final RepositoryConnectionAuditRepository audits;
    private final EntityManager entityManager;
    private final PlatformTransactionManager transactionManager;
    private final RepositoryConnectionProperties properties;

    @Override
    public RepositoryConnectResult persistVerifiedConnection(UUID tenantId, UUID workspaceId, UUID actorIdentityId,
                                                             VerifiedRepositoryEvidence evidence, String correlationId) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(workspaceId, "workspaceId");
        Objects.requireNonNull(actorIdentityId, "actorIdentityId");
        Objects.requireNonNull(evidence, "evidence");

        for (int attempt = 0; attempt <= MAX_UNIQUE_RACE_RETRIES; attempt++) {
            try {
                return executeAtomicWrite(tenantId, workspaceId, actorIdentityId, evidence, correlationId);
            } catch (RepositoryConnectionException expected) {
                throw expected;
            } catch (GitHubAuthorizationException deadlineFailure) {
                throw new RepositoryConnectionException(
                        RepositoryConnectionError.fromAuthorizationError(deadlineFailure.getError()));
            } catch (DataAccessException | TransactionException | PersistenceException dbFailure) {
                if (isUniqueViolation(dbFailure) && attempt < MAX_UNIQUE_RACE_RETRIES) {
                    continue;
                }
                throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
            } catch (RuntimeException unexpected) {
                throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
            }
        }
        throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
    }

    private RepositoryConnectResult executeAtomicWrite(UUID tenantId, UUID workspaceId, UUID actorIdentityId,
                                                       VerifiedRepositoryEvidence evidence, String correlationId) {
        GitHubAuthorizationDeadline.check();
        var tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setTimeout(Math.max(1, properties.getDbTransactionTimeoutSeconds()));

        return tx.execute(status -> {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void beforeCommit(boolean readOnly) {
                    GitHubAuthorizationDeadline.check();
                }
            });
            GitHubAuthorizationDeadline.check();

            entityManager.createNativeQuery("select set_config('app.tenant_id', :tenant, true)")
                    .setParameter("tenant", tenantId.toString()).getSingleResult();
            entityManager.createNativeQuery("select set_config('statement_timeout', '2500ms', true)")
                    .getSingleResult();

            if (correlationId == null || correlationId.isBlank() || correlationId.length() > 64) {
                throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
            }

            GithubConnectionEntity githubConnection = resolveOrCreateGithubConnection(tenantId, evidence);
            ResolvedRepo resolved = resolveOrCreateRepositoryConnection(tenantId, workspaceId, githubConnection, evidence);

            consumeAuthorizationContext(tenantId, workspaceId, actorIdentityId, evidence);

            audits.saveAndFlush(new RepositoryConnectionAuditEntity(
                    tenantId,
                    workspaceId,
                    actorIdentityId,
                    ACTION_REPOSITORY_CONNECT,
                    githubConnection.getGithubConnectionId(),
                    resolved.entity.getRepositoryConnectionId(),
                    evidence.getInstallationId(),
                    evidence.getExternalRepoId(),
                    resolved.outcome.name(),
                    correlationId));

            String fullName = resolved.entity.getRepositoryFullName() != null
                    ? resolved.entity.getRepositoryFullName()
                    : evidence.getRepositoryFullName();
            Instant createdAt = resolved.entity.getCreatedAt() != null ? resolved.entity.getCreatedAt() : Instant.now();
            Instant updatedAt = resolved.entity.getUpdatedAt() != null ? resolved.entity.getUpdatedAt() : createdAt;

            return new RepositoryConnectResult(
                    resolved.entity.getRepositoryConnectionId(),
                    resolved.entity.getWorkspaceId(),
                    resolved.entity.getGithubConnectionId(),
                    resolved.entity.getExternalRepoId(),
                    fullName,
                    resolved.entity.getDefaultBranch(),
                    resolved.entity.getStatus(),
                    createdAt,
                    updatedAt,
                    resolved.outcome);
        });
    }

    private GithubConnectionEntity resolveOrCreateGithubConnection(UUID tenantId, VerifiedRepositoryEvidence evidence) {
        var existing = githubConnections.findByTenantIdAndExternalInstallationRef(tenantId, evidence.getInstallationId());
        if (existing.isEmpty()) {
            return githubConnections.saveAndFlush(new GithubConnectionEntity(
                    tenantId,
                    evidence.getInstallationId(),
                    evidence.getCredentialRef(),
                    "CONNECTED",
                    Instant.now()));
        }
        GithubConnectionEntity found = existing.get();
        if ("PENDING".equals(found.getStatus())) {
            found.markConnected(Instant.now());
            return githubConnections.saveAndFlush(found);
        }
        if (!"CONNECTED".equals(found.getStatus())) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_CONNECTION_CONFLICT);
        }
        return found;
    }

    private ResolvedRepo resolveOrCreateRepositoryConnection(UUID tenantId, UUID workspaceId,
                                                             GithubConnectionEntity githubConnection,
                                                             VerifiedRepositoryEvidence evidence) {
        var existing = repositoryConnections.findByTenantIdAndWorkspaceIdAndExternalRepoId(
                tenantId, workspaceId, evidence.getExternalRepoId());
        if (existing.isEmpty()) {
            RepositoryConnectionEntity created = repositoryConnections.saveAndFlush(new RepositoryConnectionEntity(
                    tenantId,
                    workspaceId,
                    githubConnection.getGithubConnectionId(),
                    evidence.getExternalRepoId(),
                    evidence.getRepositoryFullName(),
                    evidence.getDefaultBranch(),
                    "ACTIVE"));
            entityManager.refresh(created);
            return new ResolvedRepo(created, RepositoryConnectOutcome.CREATED);
        }

        RepositoryConnectionEntity found = existing.get();
        if (!found.getGithubConnectionId().equals(githubConnection.getGithubConnectionId())
                || !"ACTIVE".equals(found.getStatus())) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_CONNECTION_CONFLICT);
        }
        return new ResolvedRepo(found, RepositoryConnectOutcome.REUSED);
    }

    private void consumeAuthorizationContext(UUID tenantId, UUID workspaceId, UUID actorIdentityId,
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

    private static boolean isUniqueViolation(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sqlEx && "23505".equals(sqlEx.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    private record ResolvedRepo(RepositoryConnectionEntity entity, RepositoryConnectOutcome outcome) {
    }
}
