package com.livingdocs.model;

import java.util.UUID;
import lombok.Getter;

/** Validated command for API-051 controlled repository connection reauthorization. */
@Getter
public class RepositoryReauthorizeCommand {
    private final GitHubAuthorizationUser actor;
    private final UUID repositoryConnectionId;
    private final UUID authorizationContextId;
    private final String installationId;
    private final int installationPage;
    private final String githubRepositoryId;
    private final int repositoryPage;
    private final String correlationId;

    public RepositoryReauthorizeCommand(
            GitHubAuthorizationUser actor,
            UUID repositoryConnectionId,
            UUID authorizationContextId,
            String installationId,
            int installationPage,
            String githubRepositoryId,
            int repositoryPage,
            String correlationId) {
        this.actor = actor;
        this.repositoryConnectionId = repositoryConnectionId;
        this.authorizationContextId = authorizationContextId;
        this.installationId = installationId;
        this.installationPage = installationPage;
        this.githubRepositoryId = githubRepositoryId;
        this.repositoryPage = repositoryPage;
        this.correlationId = correlationId;
    }
}
