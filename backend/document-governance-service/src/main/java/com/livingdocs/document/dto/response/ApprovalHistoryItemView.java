package com.livingdocs.document.dto.response;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.ManagerDecisionAction;
import com.livingdocs.document.model.ReviewStage;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
@JsonPropertyOrder({"approvalDecisionId", "roundNo", "approverIdentityId", "decision", "reason",
        "decidedAt", "resultingState", "resultingStage", "resultingRevision", "evidenceRefs"})
@Schema(name = "ApprovalHistoryItemView", additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
        requiredProperties = {"approvalDecisionId", "roundNo", "approverIdentityId", "decision", "reason",
                "decidedAt", "resultingState", "resultingStage", "resultingRevision", "evidenceRefs"})
public class ApprovalHistoryItemView {
    private final UUID approvalDecisionId;
    @Schema(minimum = "1")
    private final int roundNo;
    private final UUID approverIdentityId;
    private final ManagerDecisionAction decision;
    @Schema(nullable = true)
    private final String reason;
    private final Instant decidedAt;
    @Schema(nullable = true)
    private final DocumentState resultingState;
    @Schema(nullable = true)
    private final ReviewStage resultingStage;
    @Schema(nullable = true, minimum = "0", format = "int64")
    private final Long resultingRevision;
    private final List<UUID> evidenceRefs;
    @Schema(nullable = true) private final UUID approvedContentRevisionId;
    @Schema(nullable = true) private final String approvedContentHashAlgorithm;
    @Schema(nullable = true) private final String approvedContentHash;
}
