package com.livingdocs.model;

import java.util.Objects;
import java.util.UUID;
import lombok.Getter;

/** Validated command crossing the HTTP boundary into the repository connection workflow. */
@Getter
public final class RepositoryConnectCommand {
    private final GitHubAuthorizationUser actor;
    private final UUID workspaceId;
    private final UUID authorizationContextId;
    private final String installationId;
    private final int installationPage;
    private final String githubRepositoryId;
    private final int repositoryPage;
    private final String correlationId;

    public RepositoryConnectCommand(GitHubAuthorizationUser actor, UUID workspaceId, UUID authorizationContextId,
                                    String installationId, int installationPage, String githubRepositoryId,
                                    int repositoryPage, String correlationId) {
        this.actor = Objects.requireNonNull(actor, "actor");
        this.workspaceId = Objects.requireNonNull(workspaceId, "workspaceId");
        this.authorizationContextId = Objects.requireNonNull(authorizationContextId, "authorizationContextId");
        this.installationId = Objects.requireNonNull(installationId, "installationId");
        this.installationPage = installationPage;
        this.githubRepositoryId = Objects.requireNonNull(githubRepositoryId, "githubRepositoryId");
        this.repositoryPage = repositoryPage;
        this.correlationId = Objects.requireNonNull(correlationId, "correlationId");
    }
}
