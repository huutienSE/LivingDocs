package com.livingdocs.service.impl;

import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryReauthorizeCommand;
import com.livingdocs.model.RepositoryReauthorizeResult;
import com.livingdocs.model.VerifiedRepositoryEvidence;
import com.livingdocs.repository.RepositoryReauthorizationStore;
import com.livingdocs.service.GitHubRepositoryEvidenceVerifier;
import com.livingdocs.service.RepositoryReauthorizationService;
import com.livingdocs.service.S01RepositoryConnectAuthority;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Orchestrates API-051 outside any DB transaction during S01 and GitHub remote calls:
 * 1) Resolve actor tenant via S01 API-038,
 * 2) Look up target repository scope and immutable externalRepoId under tenant RLS,
 * 3) Evaluate fresh S01 Workspace-level REPOSITORY_CONNECT authority (API-039),
 * 4) Reject repo-swap payloads early before calling GitHub or consuming authorization context,
 * 5) Verify GitHub App installation & repository access (LIV-151),
 * 6) Execute atomic PostgreSQL reauthorization, revision advancement, and audit.
 */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class RepositoryReauthorizationServiceImpl implements RepositoryReauthorizationService {

    private final S01RepositoryConnectAuthority authority;
    private final GitHubRepositoryEvidenceVerifier verifier;
    private final RepositoryReauthorizationStore store;

    @Override
    public RepositoryReauthorizeResult reauthorize(RepositoryReauthorizeCommand command) {
        Objects.requireNonNull(command, "command");
        if (command.getActor() == null
                || command.getActor().getBearerToken() == null
                || command.getActor().getBearerToken().isBlank()) {
            throw new RepositoryConnectionException(RepositoryConnectionError.UNAUTHENTICATED);
        }
        if (command.getRepositoryConnectionId() == null) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }

        UUID tenantId = authority.tenant(command.getActor(), command.getCorrelationId());
        if (tenantId == null) {
            throw new RepositoryConnectionException(RepositoryConnectionError.FORBIDDEN_SCOPE);
        }

        var target = store.findTarget(tenantId, command.getRepositoryConnectionId())
                .orElseThrow(() -> new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_NOT_FOUND));

        var authorization = authority.authorize(
                command.getActor(), target.workspaceId(), command.getCorrelationId());
        if (!tenantId.equals(authorization.getTenantId())) {
            throw new RepositoryConnectionException(RepositoryConnectionError.FORBIDDEN_SCOPE);
        }

        if (!target.externalRepoId().equals(command.getGithubRepositoryId())) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_IDENTITY_MISMATCH);
        }

        VerifiedRepositoryEvidence evidence = verifier.verify(
                command.getActor(),
                tenantId,
                target.workspaceId(),
                command.getAuthorizationContextId(),
                command.getInstallationId(),
                command.getInstallationPage(),
                command.getGithubRepositoryId(),
                command.getRepositoryPage(),
                command.getCorrelationId());

        if (!target.externalRepoId().equals(evidence.getExternalRepoId())) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_IDENTITY_MISMATCH);
        }

        return store.reauthorize(
                tenantId,
                target.workspaceId(),
                command.getRepositoryConnectionId(),
                authorization.getActorIdentityId(),
                evidence,
                command.getCorrelationId());
    }
}
