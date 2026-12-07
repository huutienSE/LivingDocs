package com.livingdocs.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;

/** Typed repository connection response view; never exposes credentials or tracked branches (D01, D07, D09). */
@Getter
public class RepositoryConnectionView {
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final UUID repositoryConnectionId;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final UUID workspaceId;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final UUID githubConnectionId;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final String externalRepoId;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final String repositoryFullName;

    private final String defaultBranch;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final String status;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final Instant createdAt;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final Instant updatedAt;

    public RepositoryConnectionView(UUID repositoryConnectionId, UUID workspaceId, UUID githubConnectionId,
                                    String externalRepoId, String repositoryFullName, String defaultBranch,
                                    String status, Instant createdAt, Instant updatedAt) {
        this.repositoryConnectionId = repositoryConnectionId;
        this.workspaceId = workspaceId;
        this.githubConnectionId = githubConnectionId;
        this.externalRepoId = externalRepoId;
        this.repositoryFullName = repositoryFullName;
        this.defaultBranch = defaultBranch;
        this.status = status;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }
}
