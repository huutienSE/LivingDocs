package com.livingdocs.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;

/** Typed repository reauthorization response view; never exposes credentials or tokens. */
@Getter
public class RepositoryReauthorizationView {
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final UUID repositoryConnectionId;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final UUID workspaceId;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final UUID githubConnectionId;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final String externalRepoId;

    private final String repositoryFullName;

    private final String defaultBranch;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final String status;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final String configRevision;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final long bindingRevision;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final Instant updatedAt;

    public RepositoryReauthorizationView(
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
