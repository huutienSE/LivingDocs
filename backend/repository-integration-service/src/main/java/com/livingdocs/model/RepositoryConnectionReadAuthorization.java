package com.livingdocs.model;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Fresh S01 read authorization and effective repository scope for API-048 (D01, Q1-B1). */
public final class RepositoryConnectionReadAuthorization {
    private final UUID actorIdentityId;
    private final UUID tenantId;
    private final UUID workspaceId;
    private final RepositoryConnectionAccessLevel accessLevel;
    private final Set<UUID> authorizedRepositoryIds;
    private final long authzRevision;
    private final Instant evaluatedAt;

    public RepositoryConnectionReadAuthorization(
            UUID actorIdentityId,
            UUID tenantId,
            UUID workspaceId,
            RepositoryConnectionAccessLevel accessLevel,
            Set<UUID> authorizedRepositoryIds,
            long authzRevision,
            Instant evaluatedAt) {
        this.actorIdentityId = Objects.requireNonNull(actorIdentityId, "actorIdentityId");
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId");
        this.workspaceId = Objects.requireNonNull(workspaceId, "workspaceId");
        this.accessLevel = Objects.requireNonNull(accessLevel, "accessLevel");
        this.authorizedRepositoryIds = authorizedRepositoryIds == null ? Set.of() : Set.copyOf(authorizedRepositoryIds);
        this.authzRevision = authzRevision;
        this.evaluatedAt = Objects.requireNonNull(evaluatedAt, "evaluatedAt");
    }

    public UUID getActorIdentityId() {
        return actorIdentityId;
    }

    public UUID getTenantId() {
        return tenantId;
    }

    public UUID getWorkspaceId() {
        return workspaceId;
    }

    public RepositoryConnectionAccessLevel getAccessLevel() {
        return accessLevel;
    }

    public Set<UUID> getAuthorizedRepositoryIds() {
        return authorizedRepositoryIds;
    }

    public long getAuthzRevision() {
        return authzRevision;
    }

    public Instant getEvaluatedAt() {
        return evaluatedAt;
    }
}
