package com.livingdocs.model;

import java.time.Instant;
import java.util.UUID;
import lombok.Getter;

/** Result of API-051 repository connection reauthorization; never holds credentials or tokens. */
@Getter
public class RepositoryReauthorizeResult {
    private final UUID repositoryConnectionId;
    private final UUID workspaceId;
    private final UUID githubConnectionId;
    private final String externalRepoId;
    private final String repositoryFullName;
    private final String defaultBranch;
    private final String status;
    private final String configRevision;
    private final long bindingRevision;
    private final Instant updatedAt;

    public RepositoryReauthorizeResult(
            UUID repositoryConnectionId,
            UUID workspaceId,
            UUID githubConnectionId,
            String externalRepoId,
            String repositoryFullName,
            String defaultBranch,
            String status,
            String configRevision,
            long bindingRevision,
            Instant updatedAt) {
        this.repositoryConnectionId = repositoryConnectionId;
        this.workspaceId = workspaceId;
        this.githubConnectionId = githubConnectionId;
        this.externalRepoId = externalRepoId;
        this.repositoryFullName = repositoryFullName;
        this.defaultBranch = defaultBranch;
        this.status = status;
        this.configRevision = configRevision;
        this.bindingRevision = bindingRevision;
        this.updatedAt = updatedAt;
    }
}
