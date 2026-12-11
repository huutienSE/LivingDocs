package com.livingdocs.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

/**
 * Connection Administrator list item projection (4 common fields plus 4 operational metadata fields; D02).
 * Excludes workspaceId and all credentials/tokens.
 */
public final class AdminRepositoryConnectionListItemView extends RepositoryConnectionListItemView {
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final UUID githubConnectionId;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final String externalRepoId;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final Instant createdAt;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final Instant updatedAt;

    public AdminRepositoryConnectionListItemView(
            UUID repositoryConnectionId,
            String repositoryFullName,
            String defaultBranch,
            String status,
            UUID githubConnectionId,
            String externalRepoId,
            Instant createdAt,
            Instant updatedAt) {
        super(repositoryConnectionId, repositoryFullName, defaultBranch, status);
        this.githubConnectionId = githubConnectionId;
        this.externalRepoId = externalRepoId;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public UUID getGithubConnectionId() {
        return githubConnectionId;
    }

    public String getExternalRepoId() {
        return externalRepoId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
