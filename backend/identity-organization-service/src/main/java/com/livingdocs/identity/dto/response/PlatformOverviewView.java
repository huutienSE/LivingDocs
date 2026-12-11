package com.livingdocs.identity.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
@Schema(requiredProperties = {"activeTenants", "suspendedTenants", "activeIdentities", "inactiveIdentities", "effectivePlatformAdmins", "pendingProvisioningRequests", "approvedProvisioningRequests", "asOf"})
public final class PlatformOverviewView {
    private final long activeTenants;
    private final long suspendedTenants;
    private final long activeIdentities;
    private final long inactiveIdentities;
    private final long effectivePlatformAdmins;
    private final long pendingProvisioningRequests;
    private final long approvedProvisioningRequests;
    private final Instant asOf;
}
