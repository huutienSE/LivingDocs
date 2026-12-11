package com.livingdocs.identity.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public class TenantMembershipResponse {
    private final UUID membershipId;
    private final UUID tenantId;
    private final UUID identityId;
    @Schema(format = "email") private final String email;
    private final String status;
    private final Instant joinedAt;
}
