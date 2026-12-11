package com.livingdocs.identity.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
@Schema(requiredProperties = {"requestId", "organizationName", "purpose", "status", "createdAt"})
public class TenantProvisioningRequestView {
    private final UUID requestId;
    private final String organizationName;
    @Schema(nullable = true)
    private final String purpose;
    @Schema(allowableValues = {"PENDING", "APPROVED", "PROVISIONED", "REJECTED", "INVALIDATED"})
    private final String status;
    private final Instant createdAt;
}
