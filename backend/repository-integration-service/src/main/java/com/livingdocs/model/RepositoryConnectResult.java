package com.livingdocs.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import lombok.Getter;

/** Canonical persisted repository connection returned by API-047. */
@Getter
public final class RepositoryConnectResult {
    private final UUID repositoryConnectionId;
    private final UUID workspaceId;
    private final UUID githubConnectionId;
    private final String externalRepoId;
    private final String repositoryFullName;
    private final String defaultBranch;
    private final String status;
    private final Instant createdAt;
    private final Instant updatedAt;
    private final RepositoryConnectOutcome outcome;

    public RepositoryConnectResult(UUID repositoryConnectionId, UUID workspaceId, UUID githubConnectionId,
                                   String externalRepoId, String repositoryFullName, String defaultBranch,
                                   String status, Instant createdAt, Instant updatedAt,
                                   RepositoryConnectOutcome outcome) {
        this.repositoryConnectionId = Objects.requireNonNull(repositoryConnectionId, "repositoryConnectionId");
        this.workspaceId = Objects.requireNonNull(workspaceId, "workspaceId");
        this.githubConnectionId = Objects.requireNonNull(githubConnectionId, "githubConnectionId");
        this.externalRepoId = Objects.requireNonNull(externalRepoId, "externalRepoId");
        this.repositoryFullName = Objects.requireNonNull(repositoryFullName, "repositoryFullName");
        this.defaultBranch = defaultBranch;
        this.status = Objects.requireNonNull(status, "status");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
        this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
        this.outcome = Objects.requireNonNull(outcome, "outcome");
    }
}
