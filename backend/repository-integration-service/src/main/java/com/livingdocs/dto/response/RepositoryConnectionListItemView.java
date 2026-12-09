package com.livingdocs.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/**
 * Common repository connection list item projection returned to Repository Consumers (D02).
 * Physically omits admin-only fields so they are never serialized as null.
 */
public class RepositoryConnectionListItemView {
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final UUID repositoryConnectionId;

    private final String repositoryFullName;

    private final String defaultBranch;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final String status;

    public RepositoryConnectionListItemView(
            UUID repositoryConnectionId,
            String repositoryFullName,
            String defaultBranch,
            String status) {
        this.repositoryConnectionId = repositoryConnectionId;
        this.repositoryFullName = repositoryFullName;
        this.defaultBranch = defaultBranch;
        this.status = status;
    }

    public UUID getRepositoryConnectionId() {
        return repositoryConnectionId;
    }

    public String getRepositoryFullName() {
        return repositoryFullName;
    }

    public String getDefaultBranch() {
        return defaultBranch;
    }

    public String getStatus() {
        return status;
    }
}
