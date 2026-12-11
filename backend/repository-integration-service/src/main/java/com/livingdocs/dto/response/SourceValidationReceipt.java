package com.livingdocs.dto.response;

import com.livingdocs.dto.request.SourceTargetKind;
import com.livingdocs.dto.SourceWirePatterns;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;

@Getter
@Schema(requiredProperties = {"validationStatus", "reason", "validationId", "tenantId", "workspaceId",
        "repositoryConnectionId", "targetKind", "targetRef", "validatedHeadSha", "configRevision",
        "sourceRevision", "checkedAt", "expiresAt"})
public class SourceValidationReceipt {
    @Schema(allowableValues = "PASS") private final String validationStatus;
    @Schema(allowableValues = "CURRENT") private final String reason;
    @Schema(pattern = SourceWirePatterns.UUID) private final UUID validationId;
    @Schema(pattern = SourceWirePatterns.UUID) private final UUID tenantId;
    @Schema(pattern = SourceWirePatterns.UUID) private final UUID workspaceId;
    @Schema(pattern = SourceWirePatterns.UUID) private final UUID repositoryConnectionId;
    private final SourceTargetKind targetKind;
    @Schema(minLength = 1, maxLength = 512) private final String targetRef;
    @Schema(pattern = SourceWirePatterns.SHA) private final String validatedHeadSha;
    @Schema(minLength = 1, maxLength = 255, pattern = "\\S") private final String configRevision;
    @Schema(pattern = "^[1-9][0-9]{0,18}$") private final String sourceRevision;
    private final Instant checkedAt;
    private final Instant expiresAt;
    @lombok.Setter
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private Boolean eventAuthorityVerified;

    public SourceValidationReceipt(String validationStatus, String reason, UUID validationId, UUID tenantId,
                                    UUID workspaceId, UUID repositoryConnectionId, SourceTargetKind targetKind,
                                    String targetRef, String validatedHeadSha, String configRevision,
                                    String sourceRevision, Instant checkedAt, Instant expiresAt) {
        this.validationStatus = validationStatus;
        this.reason = reason;
        this.validationId = validationId;
        this.tenantId = tenantId;
        this.workspaceId = workspaceId;
        this.repositoryConnectionId = repositoryConnectionId;
        this.targetKind = targetKind;
        this.targetRef = targetRef;
        this.validatedHeadSha = validatedHeadSha;
        this.configRevision = configRevision;
        this.sourceRevision = sourceRevision;
        this.checkedAt = checkedAt;
        this.expiresAt = expiresAt;
    }
}
