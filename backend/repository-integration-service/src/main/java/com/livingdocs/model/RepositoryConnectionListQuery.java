package com.livingdocs.model;

import java.util.Objects;
import java.util.UUID;

/** Validated query input for API-048 repository connection listing. */
public final class RepositoryConnectionListQuery {
    private final GitHubAuthorizationUser actor;
    private final UUID workspaceId;
    private final int page;
    private final int size;
    private final boolean defaultSizeUsed;
    private final String correlationId;

    public RepositoryConnectionListQuery(
            GitHubAuthorizationUser actor,
            UUID workspaceId,
            int page,
            int size,
            boolean defaultSizeUsed,
            String correlationId) {
        this.actor = Objects.requireNonNull(actor, "actor");
        this.workspaceId = Objects.requireNonNull(workspaceId, "workspaceId");
        this.page = page;
        this.size = size;
        this.defaultSizeUsed = defaultSizeUsed;
        this.correlationId = correlationId;
    }

    public GitHubAuthorizationUser getActor() {
        return actor;
    }

    public UUID getWorkspaceId() {
        return workspaceId;
    }

    public int getPage() {
        return page;
    }

    public int getSize() {
        return size;
    }

    public boolean isDefaultSizeUsed() {
        return defaultSizeUsed;
    }

    public String getCorrelationId() {
        return correlationId;
    }
}
