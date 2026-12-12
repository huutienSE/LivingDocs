package com.livingdocs.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;

/**
 * Consumer projection for API-049 repository connection detail.
 * Physically omits admin-only operational fields and never exposes credentials or tokens.
 */
@Getter
public class RepositoryConnectionDetailView {
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final UUID repositoryConnectionId;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final UUID workspaceId;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final String externalRepoId;

    private final String repositoryFullName;

    private final String githubOwner;

    private final String defaultBranch;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final String status;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final String configRevision;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final String verificationMode;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final Instant createdAt;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final Instant updatedAt;

    public RepositoryConnectionDetailView(
            UUID repositoryConnectionId,
            UUID workspaceId,
            String externalRepoId,
            String repositoryFullName,
            String defaultBranch,
            String status,
            String configRevision,
            Instant createdAt,
            Instant updatedAt) {
        this.repositoryConnectionId = repositoryConnectionId;
        this.workspaceId = workspaceId;
        this.externalRepoId = externalRepoId;
        this.repositoryFullName = repositoryFullName;
        this.githubOwner = extractGithubOwner(repositoryFullName);
        this.defaultBranch = defaultBranch;
        this.status = status;
        this.configRevision = configRevision;
        this.verificationMode = "STORED_STATE";
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    private static String extractGithubOwner(String fullName) {
        if (fullName == null) {
            return null;
        }
        int slash = fullName.indexOf('/');
        if (slash <= 0) {
            return null;
        }
        return fullName.substring(0, slash);
    }
}
