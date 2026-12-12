package com.livingdocs.model;

import java.time.Instant;
import java.util.UUID;
import lombok.Getter;

/** Domain result returned by RepositoryDisconnectionService / RepositoryDisconnectionStore (API-050). */
@Getter
public final class RepositoryDisconnectResult {
    private final UUID repositoryConnectionId;
    private final UUID workspaceId;
    private final UUID githubConnectionId;
    private final String externalRepoId;
    private final String repositoryFullName;
    private final String status;
    private final String configRevision;
    private final long bindingRevision;
    private final Instant disconnectedAt;
    private final String reason;
    private final Instant updatedAt;
    private final RepositoryDisconnectOutcome outcome;

    public RepositoryDisconnectResult(
            UUID repositoryConnectionId,
            UUID workspaceId,
            UUID githubConnectionId,
            String externalRepoId,
            String repositoryFullName,
            String status,
            String configRevision,
            long bindingRevision,
            Instant disconnectedAt,
            String reason,
            Instant updatedAt,
            RepositoryDisconnectOutcome outcome) {
        this.repositoryConnectionId = repositoryConnectionId;
        this.workspaceId = workspaceId;
        this.githubConnectionId = githubConnectionId;
        this.externalRepoId = externalRepoId;
        this.repositoryFullName = repositoryFullName;
        this.status = status;
        this.configRevision = configRevision;
        this.bindingRevision = bindingRevision;
        this.disconnectedAt = disconnectedAt;
        this.reason = reason;
        this.updatedAt = updatedAt;
        this.outcome = outcome;
    }
}
