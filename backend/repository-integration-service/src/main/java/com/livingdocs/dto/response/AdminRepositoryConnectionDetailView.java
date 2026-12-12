package com.livingdocs.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;

/**
 * Administrator projection for API-049 repository connection detail.
 * Adds operational installation and disconnection metadata while excluding credentials/tokens.
 */
@Getter
public final class AdminRepositoryConnectionDetailView extends RepositoryConnectionDetailView {
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final UUID githubConnectionId;

    private final Instant disconnectedAt;

    private final String disconnectReason;

    public AdminRepositoryConnectionDetailView(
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
        super(repositoryConnectionId, workspaceId, externalRepoId, repositoryFullName,
                defaultBranch, status, configRevision, createdAt, updatedAt);
        this.githubConnectionId = githubConnectionId;
        this.disconnectedAt = disconnectedAt;
        this.disconnectReason = disconnectReason;
    }
}
