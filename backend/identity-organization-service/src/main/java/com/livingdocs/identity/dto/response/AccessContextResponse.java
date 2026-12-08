package com.livingdocs.identity.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public class AccessContextResponse {
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final UUID identityId;
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, format = "email")
    private final String email;
    @Schema(nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    private final UUID tenantId;
    @Schema(nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    private final String tenantName;
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final long authzRevision;
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final Instant evaluatedAt;
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final List<String> tenantRoles;
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final List<String> tenantPermissions;
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final List<WorkspaceGrant> workspaceGrants;

    @Getter
    @RequiredArgsConstructor
    public static class WorkspaceGrant {
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
        private final UUID workspaceId;
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
        private final String workspaceName;
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
        private final UUID workspaceMembershipId;
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
        private final List<String> roles;
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
        private final List<String> permissions;
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
        private final List<UUID> repositoryIds;
        private final List<RepositoryGrantStatus> repositoryGrantStatuses;

        public WorkspaceGrant(UUID workspaceId, String workspaceName, UUID workspaceMembershipId,
                              List<String> roles, List<String> permissions, List<UUID> repositoryIds) {
            this(workspaceId, workspaceName, workspaceMembershipId, roles, permissions, repositoryIds, List.of());
        }
    }

    @Getter
    @RequiredArgsConstructor
    public static class RepositoryGrantStatus {
        private final UUID grantId;
        private final UUID repositoryConnectionId;
        private final String status;
        private final String verificationStatus;
        private final boolean effective;
        private final String effectiveReason;
    }
}
