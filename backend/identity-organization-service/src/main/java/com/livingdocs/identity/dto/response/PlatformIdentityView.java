package com.livingdocs.identity.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
@Schema(requiredProperties = {"identityId", "email", "status", "createdAt", "updatedAt", "activeTenantId", "platformAdminAssigned", "version"})
public final class PlatformIdentityView {
    public enum Status { ACTIVE, DISABLED, OTHER_INACTIVE }

    private final UUID identityId;
    private final String email;
    private final Status status;
    private final Instant createdAt;
    private final Instant updatedAt;
    @Schema(nullable = true)
    private final UUID activeTenantId;
    private final boolean platformAdminAssigned;
    private final long version;

    @Getter
    @RequiredArgsConstructor
    @Schema(name = "PlatformIdentitySummary", requiredProperties = {"identityId", "emailMasked", "status", "createdAt"})
    public static final class Summary {
        private final UUID identityId;
        private final String emailMasked;
        private final Status status;
        private final Instant createdAt;
    }

    @Getter
    @RequiredArgsConstructor
    @Schema(name = "PlatformIdentityStatusResult", requiredProperties = {"identityId", "status", "version"})
    public static final class StatusResult {
        private final UUID identityId;
        private final Status status;
        private final long version;
    }

    @Getter
    @RequiredArgsConstructor
    @Schema(name = "PlatformAdminAssignmentResult", requiredProperties = {"identityId", "platformAdminAssigned", "version", "platformAuthzRevision"})
    public static final class AssignmentResult {
        private final UUID identityId;
        private final boolean platformAdminAssigned;
        private final long version;
        private final long platformAuthzRevision;
    }
}
