package com.livingdocs.model;

import java.time.Instant;
import java.util.UUID;
import lombok.Getter;

/** Read-only repository connection record projected for API-049; never holds credentials. */
@Getter
public class RepositoryConnectionDetailRecord {
    private final UUID repositoryConnectionId;
    private final UUID workspaceId;
    private final UUID githubConnectionId;
    private final String externalRepoId;
    private final String repositoryFullName;
    private final String defaultBranch;
    private final String status;
    private final String configRevision;
    private final Instant disconnectedAt;
    private final String disconnectReason;
    private final Instant createdAt;
    private final Instant updatedAt;

    public RepositoryConnectionDetailRecord(
            UUID repositoryConnectionId,
            UUID workspaceId,
            UUID githubConnectionId,
            String externalRepoId,
            String repositoryFullName,
            String defaultBranch,
            String status,
            String configRevision,
            Instant disconnectedAt,
            String disconnectReason,
            Instant createdAt,
            Instant updatedAt) {
        this.repositoryConnectionId = repositoryConnectionId;
        this.workspaceId = workspaceId;
        this.githubConnectionId = githubConnectionId;
        this.externalRepoId = externalRepoId;
        this.repositoryFullName = repositoryFullName;
        this.defaultBranch = defaultBranch;
        this.status = status;
        this.configRevision = configRevision;
        this.disconnectedAt = disconnectedAt;
        this.disconnectReason = disconnectReason;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }
}
