package com.livingdocs.model;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.Getter;

/** A validated S01 projection, not a cached authorization decision. */
@Getter
public final class S01AccessSnapshot {
    private final UUID tenantId;
    private final Set<String> tenantPermissions;
    private final long authzRevision;
    private final Instant evaluatedAt;
    private final Map<UUID, WorkspaceGrant> workspaceGrants;

    public S01AccessSnapshot(UUID tenantId, Map<UUID, WorkspaceGrant> workspaceGrants) {
        this(tenantId, Set.of(), 0L, Instant.EPOCH, workspaceGrants);
    }

    public S01AccessSnapshot(
            UUID tenantId,
            Set<String> tenantPermissions,
            long authzRevision,
            Instant evaluatedAt,
            Map<UUID, WorkspaceGrant> workspaceGrants) {
        this.tenantId = tenantId;
        this.tenantPermissions = tenantPermissions == null ? Set.of() : Set.copyOf(tenantPermissions);
        this.authzRevision = authzRevision;
        this.evaluatedAt = evaluatedAt == null ? Instant.EPOCH : evaluatedAt;
        this.workspaceGrants = workspaceGrants == null ? Map.of() : Map.copyOf(workspaceGrants);
    }

    @Getter
    public static final class WorkspaceGrant {
        private final Set<String> roles;
        private final Set<String> permissions;
        private final Set<UUID> repositoryIds;

        public WorkspaceGrant(Set<String> roles, Set<String> permissions) {
            this(roles, permissions, Set.of());
        }

        public WorkspaceGrant(Set<String> roles, Set<String> permissions, Set<UUID> repositoryIds) {
            this.roles = roles == null ? Set.of() : Set.copyOf(roles);
            this.permissions = permissions == null ? Set.of() : Set.copyOf(permissions);
            this.repositoryIds = repositoryIds == null ? Set.of() : Set.copyOf(repositoryIds);
        }
    }
}
