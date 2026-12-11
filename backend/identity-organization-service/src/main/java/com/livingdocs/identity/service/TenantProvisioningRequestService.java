package com.livingdocs.identity.service;

import com.livingdocs.identity.dto.request.TenantProvisioningRequestCreate;
import com.livingdocs.identity.dto.response.TenantProvisioningRequestPage;
import com.livingdocs.identity.dto.response.TenantProvisioningRequestView;
import java.util.UUID;

public interface TenantProvisioningRequestService {
    Submission submit(UUID actor, UUID key, TenantProvisioningRequestCreate body);

    TenantProvisioningRequestPage listOwn(UUID actor, int page, int size);

    record Submission(boolean firstApplication, TenantProvisioningRequestView request) {}

    final class Conflict extends RuntimeException {
        public enum Reason {
            IDEMPOTENCY_CONFLICT("This key was already used with different request data"),
            TENANT_PROVISIONING_REQUEST_ALREADY_OPEN("You already have an open tenant provisioning request"),
            ACTIVE_TENANT_MEMBERSHIP_EXISTS("You already have an active tenant membership");

            private final String detail;

            Reason(String detail) {
                this.detail = detail;
            }
        }

        private final Reason reason;

        public Conflict(Reason reason) {
            super(reason.detail);
            this.reason = reason;
        }

        public String code() {
            return reason.name();
        }
    }
}
