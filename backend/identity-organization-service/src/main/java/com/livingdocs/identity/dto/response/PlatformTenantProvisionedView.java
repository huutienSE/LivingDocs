package com.livingdocs.identity.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
@Schema(requiredProperties = {"approvedProvisionRequestId", "tenantId", "tenantName", "tenantStatus",
        "initialOwnerIdentityId", "initialOwnerMembershipId", "provisionedAt"})
public class PlatformTenantProvisionedView {
    private final UUID approvedProvisionRequestId;
    private final UUID tenantId;
    private final String tenantName;
    @Schema(allowableValues = {"ACTIVE"})
    private final String tenantStatus;
    private final UUID initialOwnerIdentityId;
    private final UUID initialOwnerMembershipId;
    private final Instant provisionedAt;
}
