package com.livingdocs.identity.service;

import com.livingdocs.identity.dto.request.PlatformAdminAssignmentRequest;
import com.livingdocs.identity.dto.request.PlatformIdentityStatusRequest;
import com.livingdocs.identity.dto.request.PlatformTenantStatusRequest;
import com.livingdocs.identity.dto.response.PlatformAdminAuditEventView;
import com.livingdocs.identity.dto.response.PlatformCursorPage;
import com.livingdocs.identity.dto.response.PlatformIdentityView;
import com.livingdocs.identity.dto.response.PlatformOverviewView;
import com.livingdocs.identity.dto.response.PlatformTenantView;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;

public interface PlatformAdministrationService {
    record Actor(UUID identityId, long authnVersion) {}

    record AuditQuery(String action, UUID actorIdentityId, PlatformAdminAuditEventView.TargetKind targetKind,
                      UUID targetId, Instant from, Instant to, String cursor, int size) {}

    PlatformOverviewView overview(Actor actor);
    PlatformCursorPage<PlatformTenantView.Summary> tenants(Actor actor, PlatformTenantStatusRequest.Status status,
            String prefix, String cursor, int size);
    PlatformTenantView tenant(Actor actor, UUID tenantId);
    PlatformTenantView.StatusResult setTenantStatus(Actor actor, UUID id, PlatformTenantStatusRequest request, String correlation);
    PlatformCursorPage<PlatformIdentityView.Summary> identities(Actor actor, PlatformIdentityView.Status status,
            String email, String cursor, int size);
    PlatformIdentityView identity(Actor actor, UUID identityId);
    PlatformIdentityView.StatusResult setIdentityStatus(Actor actor, UUID id, PlatformIdentityStatusRequest request,
            String correlation);
    PlatformIdentityView.AssignmentResult setPlatformAdmin(Actor actor, UUID id, PlatformAdminAssignmentRequest request,
            String correlation);
    PlatformCursorPage<PlatformAdminAuditEventView> audit(Actor actor, AuditQuery query);

    @Getter
    final class AdministrationFailure extends RuntimeException {
        private final Reason reason;

        public AdministrationFailure(Reason reason) {
            super(reason.description);
            this.reason = reason;
        }
    }

    @Getter
    enum Reason {
        NOT_FOUND("PLATFORM_TARGET_NOT_FOUND", "The platform administration target was not found"),
        STALE("STALE_VERSION", "Reload the target and try again"),
        LAST_OWNER("LAST_ELIGIBLE_TENANT_OWNER", "The Tenant requires an eligible Owner"),
        LAST_ADMIN("LAST_EFFECTIVE_PLATFORM_ADMIN", "The platform requires an effective administrator"),
        SELF_ACTION("PLATFORM_SELF_ACTION_FORBIDDEN", "This action cannot be applied to your own Identity"),
        INELIGIBLE("PLATFORM_TARGET_INELIGIBLE", "The target is not eligible for this action"),
        REVOKE_FIRST("PLATFORM_ADMIN_REVOCATION_REQUIRED", "Revoke the active Platform Admin assignment first"),
        TOKEN_REVOKED("ACCESS_TOKEN_REVOKED", "Sign in again"),
        UNAVAILABLE("AUTHORITY_UNAVAILABLE", "The platform authority is temporarily unavailable");

        private final String code;
        private final String description;

        Reason(String code, String description) {
            this.code = code;
            this.description = description;
        }
    }
}
