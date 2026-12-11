package com.livingdocs.identity.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
@Schema(requiredProperties = {"auditId", "source", "actorIdentityId", "action", "targetKind", "targetId", "occurredAt", "correlationId", "reason", "oldState", "newState"})
public final class PlatformAdminAuditEventView {
    public enum Source { PLATFORM_AUTHORITY, PROVISIONING_REQUEST }
    public enum TargetKind { TENANT, IDENTITY, CATALOG, PROVISIONING_REQUEST }

    private final UUID auditId;
    private final Source source;
    @Schema(nullable = true)
    private final UUID actorIdentityId;
    private final String action;
    private final TargetKind targetKind;
    @Schema(nullable = true)
    private final UUID targetId;
    private final Instant occurredAt;
    @Schema(nullable = true)
    private final String correlationId;
    @Schema(nullable = true)
    private final String reason;
    @Schema(nullable = true)
    private final String oldState;
    @Schema(nullable = true)
    private final String newState;
}
