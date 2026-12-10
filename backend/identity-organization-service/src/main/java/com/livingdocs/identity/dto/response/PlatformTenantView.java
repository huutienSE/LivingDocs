package com.livingdocs.identity.dto.response;

import com.livingdocs.identity.dto.request.PlatformTenantStatusRequest.Status;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
@Schema(requiredProperties = {"tenantId", "name", "status", "createdAt", "authzRevision", "activeMemberCount", "eligibleOwnerCount"})
public final class PlatformTenantView {
    private final UUID tenantId;
    private final String name;
    private final Status status;
    private final Instant createdAt;
    private final long authzRevision;
    private final long activeMemberCount;
    private final long eligibleOwnerCount;

    @Getter
    @RequiredArgsConstructor
    @Schema(name = "PlatformTenantSummary", requiredProperties = {"tenantId", "name", "status", "createdAt"})
    public static final class Summary {
        private final UUID tenantId;
        private final String name;
        private final Status status;
        private final Instant createdAt;
    }

    @Getter
    @RequiredArgsConstructor
    @Schema(name = "PlatformTenantStatusResult", requiredProperties = {"tenantId", "status", "authzRevision"})
    public static final class StatusResult {
        private final UUID tenantId;
        private final Status status;
        private final long authzRevision;
    }
}
