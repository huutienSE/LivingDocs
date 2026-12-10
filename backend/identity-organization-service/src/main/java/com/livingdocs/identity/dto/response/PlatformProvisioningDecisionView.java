package com.livingdocs.identity.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
@Schema(requiredProperties = {"requestId", "status", "version", "decidedAt"})
public class PlatformProvisioningDecisionView {
    public enum Status { APPROVED, REJECTED }

    private final UUID requestId;
    private final Status status;
    @Schema(minimum = "1")
    private final long version;
    private final Instant decidedAt;
}
