package com.livingdocs.document.dto.request;

import com.livingdocs.document.model.ManagerDecision;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Body of API-124. Unknown properties are rejected by the shared Jackson configuration. */
@Schema(name = "ManagerDecisionRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record ManagerDecisionRequest(
        @NotNull ManagerDecision decision,
        @Size(max = 2000) @Schema(nullable = true, description = "Required for RETURN_TO_STAFF, RETURN_TO_DEVELOPER and REJECT.")
        String reason,
        @Pattern(regexp = "^[A-Za-z0-9._:-]{1,128}$") @Schema(nullable = true,
                description = "Opaque S02 source evidence reference, if the Manager cites one.")
        String sourceEvidenceRef) {}
