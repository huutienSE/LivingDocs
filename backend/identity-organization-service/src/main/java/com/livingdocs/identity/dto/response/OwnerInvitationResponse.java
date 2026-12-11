package com.livingdocs.identity.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public class OwnerInvitationResponse {
    private final UUID invitationId;
    private final UUID tenantId;
    @Schema(format = "email") private final String recipientEmail;
    private final String status;
    private final Instant expiresAt;
    private final Instant createdAt;
}
