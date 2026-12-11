package com.livingdocs.identity.service;

import com.livingdocs.identity.dto.request.PlatformTenantProvisionRequest;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;

public interface PlatformTenantProvisioningService {
    Execution provision(UUID actor, UUID key, PlatformTenantProvisionRequest request, String correlationId);

    enum Outcome { PREPARED, PROVISIONED, INVALIDATED }

    record Execution(Outcome outcome, boolean firstApplication, UUID requestId, UUID tenantId, String tenantName,
                     UUID ownerIdentityId, UUID ownerMembershipId, Instant completedAt) {}

    @Getter
    final class ProvisioningFailure extends RuntimeException {
        private final Reason reason;

        public ProvisioningFailure(Reason reason) {
            super(reason.detail);
            this.reason = reason;
        }
    }

    @Getter
    @lombok.RequiredArgsConstructor
    enum Reason {
        NOT_FOUND("PROVISIONING_REQUEST_NOT_FOUND", "The provisioning request does not exist"),
        KEY_CONFLICT("IDEMPOTENCY_CONFLICT", "This key was used with different provisioning data"),
        NOT_APPROVED("PROVISIONING_REQUEST_NOT_APPROVED", "The request is not approved"),
        VERSION_CONFLICT("PROVISIONING_REQUEST_VERSION_CONFLICT", "Reload the approved request before provisioning"),
        ALREADY_PROVISIONED("PROVISIONING_REQUEST_ALREADY_PROVISIONED", "The request was already provisioned"),
        APPROVAL_UNVERIFIED("PROVISIONING_REQUEST_APPROVAL_UNVERIFIED", "The approval audit could not be verified"),
        INVALIDATED("PROVISIONING_REQUEST_APPROVAL_INVALIDATED", "The requester no longer meets provisioning eligibility");

        private final String code;
        private final String detail;
    }
}
