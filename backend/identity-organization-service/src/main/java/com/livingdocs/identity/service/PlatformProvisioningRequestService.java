package com.livingdocs.identity.service;

import com.livingdocs.identity.dto.request.PlatformProvisioningDecisionRequest;
import com.livingdocs.identity.dto.response.PlatformProvisioningDecisionView;
import com.livingdocs.identity.dto.response.PlatformProvisioningRequestPage;
import java.util.UUID;
import lombok.Getter;
import org.springframework.http.HttpStatus;

public interface PlatformProvisioningRequestService {
    PlatformProvisioningRequestPage list(UUID actor, PlatformProvisioningRequestPage.Status status, int page, int size);

    PlatformProvisioningDecisionView decide(UUID actor, UUID request, UUID key,
                                            PlatformProvisioningDecisionRequest body, String correlationId);

    @Getter
    final class DecisionFailure extends RuntimeException {
        private final HttpStatus status;
        private final String code;

        public DecisionFailure(HttpStatus status, String code, String detail) {
            super(detail);
            this.status = status;
            this.code = code;
        }
    }
}
