package com.livingdocs.service.impl;

import com.livingdocs.client.GitHubAppJwtSigner;
import com.livingdocs.client.GitHubAuthorizationAppCatalog;
import com.livingdocs.client.GitHubAuthorizationClient;
import com.livingdocs.config.RepositoryConnectionProperties;
import com.livingdocs.entity.GitHubAuthorizationContextEntity;
import com.livingdocs.exception.GitHubAuthorizationException;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.GitHubAppProfile;
import com.livingdocs.model.GitHubAuthorizationDeadline;
import com.livingdocs.model.GitHubAuthorizationDiscovery;
import com.livingdocs.model.GitHubAuthorizationError;
import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.model.GitHubInstallationPermissions;
import com.livingdocs.model.GitHubUserAuthorization;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.VerifiedRepositoryEvidence;
import com.livingdocs.repository.GitHubAuthorizationContextRepository;
import com.livingdocs.security.GitHubAuthorizationContextCodec;
import com.livingdocs.service.GitHubRepositoryEvidenceVerifier;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Verifies D03 GitHub evidence outside long DB transactions:
 * context ownership/state/config, discovery pages, App permissions, and repository-scoped installation proof.
 */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class GitHubRepositoryEvidenceVerifierImpl implements GitHubRepositoryEvidenceVerifier {

    private static final Map<String, Integer> PERMISSION_LEVEL = Map.of("read", 1, "write", 2, "admin", 3);

    private final GitHubAuthorizationContextRepository contexts;
    private final GitHubAuthorizationContextCodec codec;
    private final GitHubAuthorizationClient github;
    private final GitHubAuthorizationAppCatalog catalog;
    private final GitHubAppJwtSigner signer;
    private final RepositoryConnectionProperties repoProps;
    private final EntityManager entityManager;
    private final PlatformTransactionManager transactionManager;

    @Override
    public VerifiedRepositoryEvidence verify(GitHubAuthorizationUser actor, UUID tenantId, UUID workspaceId,
                                             UUID authorizationContextId, String installationId, int installationPage,
                                             String githubRepositoryId, int repositoryPage, String correlationId) {
        try {
            LoadedContext context = loadAndValidateContext(actor, tenantId, workspaceId, authorizationContextId);

            var installations = github.installations(
                    context.userAuth.getAccessToken(), context.entity.getAppId(), installationPage, correlationId);
            GitHubAuthorizationDiscovery.Installation selectedInstallation = installations.getItems().stream()
                    .filter(item -> installationId.equals(item.getInstallationId()))
                    .findFirst()
                    .orElseThrow(() -> new RepositoryConnectionException(
                            RepositoryConnectionError.INSTALLATION_SELECTION_CHANGED));
            if (selectedInstallation.isSuspended()) {
                throw new RepositoryConnectionException(RepositoryConnectionError.GITHUB_INSTALLATION_SUSPENDED);
            }

            var repositories = github.repositories(
                    context.userAuth.getAccessToken(), installationId, repositoryPage, correlationId);
            boolean repoFound = repositories.getItems().stream()
                    .anyMatch(repo -> githubRepositoryId.equals(repo.getRepositoryId()) && repo.isCanRead());
            if (!repoFound) {
                throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_SELECTION_CHANGED);
            }

            GitHubAppProfile profile = catalog.read(correlationId);
            if (!profile.getAppId().equals(context.entity.getAppId())) {
                throw new RepositoryConnectionException(RepositoryConnectionError.AUTHORIZATION_CONFIGURATION_CHANGED);
            }
            GitHubInstallationPermissions installationPermissions = catalog.installation(
                    profile, selectedInstallation, correlationId);
            if (installationPermissions.getInstallation().isSuspended()) {
                throw new RepositoryConnectionException(RepositoryConnectionError.GITHUB_INSTALLATION_SUSPENDED);
            }
            if (!hasBaselineReadPermissions(installationPermissions.getPermissions())) {
                throw new RepositoryConnectionException(RepositoryConnectionError.GITHUB_INSUFFICIENT_PERMISSIONS);
            }

            String credentialRef = catalog.resolvedKeyReference();
            String appJwt = signer.sign(credentialRef);
            var proof = github.verifyScopedRepositoryAccess(
                    appJwt,
                    installationId,
                    githubRepositoryId,
                    correlationId,
                    repoProps.getGithubCallTimeout(),
                    repoProps.getMaxTransientRetries());

            Instant now = Instant.now();
            if (!now.isBefore(context.userAuth.getExpiresAt()) || !now.isBefore(context.entity.getExpiresAt())) {
                throw new RepositoryConnectionException(RepositoryConnectionError.AUTHORIZATION_CONTEXT_EXPIRED);
            }
            GitHubAuthorizationDeadline.check();

            return new VerifiedRepositoryEvidence(
                    authorizationContextId,
                    context.entity.getRowRevision(),
                    context.entity.getAppId(),
                    context.entity.getAppConfigVersion(),
                    context.entity.getExpiresAt(),
                    installationId,
                    credentialRef,
                    proof.getExternalRepoId(),
                    proof.getFullName(),
                    proof.getDefaultBranch());
        } catch (RepositoryConnectionException ex) {
            throw ex;
        } catch (GitHubAuthorizationException ex) {
            throw new RepositoryConnectionException(RepositoryConnectionError.fromAuthorizationError(ex.getError()));
        } catch (RuntimeException ex) {
            throw new RepositoryConnectionException(RepositoryConnectionError.GITHUB_VERIFICATION_UNAVAILABLE);
        }
    }

    private LoadedContext loadAndValidateContext(GitHubAuthorizationUser actor, UUID tenantId,
                                                   UUID workspaceId, UUID contextId) {
        GitHubAuthorizationDeadline.check();
        var tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setReadOnly(true);
        tx.setTimeout(2);
        GitHubAuthorizationContextEntity row;
        try {
            row = tx.execute(status -> {
                entityManager.createNativeQuery("select set_config('app.tenant_id', :tenant, true)")
                        .setParameter("tenant", tenantId.toString()).getSingleResult();
                entityManager.createNativeQuery("select set_config('statement_timeout', '1500ms', true)").getSingleResult();
                var entity = contexts.findByTenantIdAndActorIdentityIdAndContextId(tenantId, actor.getIdentityId(), contextId)
                        .orElseThrow(() -> new RepositoryConnectionException(
                                RepositoryConnectionError.AUTHORIZATION_CONTEXT_NOT_FOUND));
                if (!workspaceId.equals(entity.getWorkspaceId())) {
                    throw new RepositoryConnectionException(RepositoryConnectionError.AUTHORIZATION_CONTEXT_NOT_FOUND);
                }
                return entity;
            });
        } catch (RepositoryConnectionException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new RepositoryConnectionException(RepositoryConnectionError.GITHUB_VERIFICATION_UNAVAILABLE);
        }
        if (row == null) {
            throw new RepositoryConnectionException(RepositoryConnectionError.AUTHORIZATION_CONTEXT_NOT_FOUND);
        }

        if (!Instant.now().isBefore(row.getExpiresAt())) {
            throw new RepositoryConnectionException(RepositoryConnectionError.AUTHORIZATION_CONTEXT_EXPIRED);
        }
        if (!catalog.configurationVersion(row.getAppId()).equals(row.getAppConfigVersion())) {
            throw new RepositoryConnectionException(RepositoryConnectionError.AUTHORIZATION_CONFIGURATION_CHANGED);
        }
        if (Set.of("PENDING", "EXCHANGING").contains(row.getStatus())) {
            throw new RepositoryConnectionException(RepositoryConnectionError.AUTHORIZATION_CONTEXT_NOT_READY);
        }
        if (!"AUTHORIZED".equals(row.getStatus())) {
            throw new RepositoryConnectionException(RepositoryConnectionError.AUTHORIZATION_CONTEXT_CONSUMED);
        }

        return new LoadedContext(row, unsealCredential(row));
    }

    private GitHubUserAuthorization unsealCredential(GitHubAuthorizationContextEntity row) {
        var payload = codec.openCredential(row.binding(), row.getCredentialKeyVersion(), row.getSecretPayload());
        String token = payload.path("accessToken").asString("");
        String githubUser = payload.path("githubUserId").asString("");
        try {
            Instant tokenExpires = Instant.ofEpochSecond(Long.parseLong(payload.path("expiresAt").toString()));
            if (!token.matches("ghu_[A-Za-z0-9_]{8,255}")
                    || !githubUser.equals(row.getGithubUserId())
                    || row.getTokenExpiresAt() == null
                    || tokenExpires.getEpochSecond() != row.getTokenExpiresAt().getEpochSecond()) {
                throw new GitHubAuthorizationException(GitHubAuthorizationError.AUTHORIZATION_CONTEXT_UNAVAILABLE);
            }
            if (!Instant.now().isBefore(tokenExpires)) {
                throw new RepositoryConnectionException(RepositoryConnectionError.GITHUB_REAUTHORIZATION_REQUIRED);
            }
            Instant effectiveExpiry = row.getExpiresAt().isBefore(tokenExpires) ? row.getExpiresAt() : tokenExpires;
            return new GitHubUserAuthorization(token, githubUser, effectiveExpiry);
        } catch (RepositoryConnectionException | GitHubAuthorizationException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new RepositoryConnectionException(RepositoryConnectionError.GITHUB_VERIFICATION_UNAVAILABLE);
        }
    }

    private static boolean hasBaselineReadPermissions(Map<String, String> granted) {
        return hasAtLeastRead(granted, "contents")
                && hasAtLeastRead(granted, "pull_requests")
                && hasAtLeastRead(granted, "metadata");
    }

    private static boolean hasAtLeastRead(Map<String, String> granted, String permission) {
        String levelName = granted.get(permission);
        if (levelName == null) {
            return false;
        }
        Integer level = PERMISSION_LEVEL.get(levelName);
        return level != null && level >= 1;
    }

    private record LoadedContext(GitHubAuthorizationContextEntity entity, GitHubUserAuthorization userAuth) {
    }
}
