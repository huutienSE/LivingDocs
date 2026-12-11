package com.livingdocs.service.impl;

import com.livingdocs.model.RepositoryConnectCommand;
import com.livingdocs.model.RepositoryConnectResult;
import com.livingdocs.repository.RepositoryConnectionStore;
import com.livingdocs.service.GitHubRepositoryEvidenceVerifier;
import com.livingdocs.service.RepositoryConnectionService;
import com.livingdocs.service.S01RepositoryConnectAuthority;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Orchestrates API-047 in strict D06 order:
 * 1) S01 authority (API-038 + API-039),
 * 2) GitHub provider evidence & scoped access proof,
 * 3) Short local atomic persistence + audit (outside remote calls).
 */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class RepositoryConnectionServiceImpl implements RepositoryConnectionService {

    private final S01RepositoryConnectAuthority authority;
    private final GitHubRepositoryEvidenceVerifier verifier;
    private final RepositoryConnectionStore store;

    @Override
    public RepositoryConnectResult connect(RepositoryConnectCommand command) {
        var authorization = authority.authorize(command.getActor(), command.getWorkspaceId(), command.getCorrelationId());
        var evidence = verifier.verify(
                command.getActor(),
                authorization.getTenantId(),
                command.getWorkspaceId(),
                command.getAuthorizationContextId(),
                command.getInstallationId(),
                command.getInstallationPage(),
                command.getGithubRepositoryId(),
                command.getRepositoryPage(),
                command.getCorrelationId());
        return store.persistVerifiedConnection(
                authorization.getTenantId(),
                command.getWorkspaceId(),
                authorization.getActorIdentityId(),
                evidence,
                command.getCorrelationId());
    }
}
