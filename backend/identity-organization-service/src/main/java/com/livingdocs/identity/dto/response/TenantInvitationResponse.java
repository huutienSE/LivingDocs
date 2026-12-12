package com.livingdocs.identity.dto.response;

import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public class TenantInvitationResponse {
    private final UUID invitationId;
    private final UUID tenantId;
    private final String status;
    private final Instant expiresAt;
}
