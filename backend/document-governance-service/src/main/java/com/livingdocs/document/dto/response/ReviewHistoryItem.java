package com.livingdocs.document.dto.response;

import com.livingdocs.document.model.*;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.Builder;
import lombok.Getter;

@Getter @Builder
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
        requiredProperties = {"id", "origin", "actorRef", "action", "occurredAt"})
public class ReviewHistoryItem {
    @Schema(description = "Source-qualified immutable record key, e.g. AUDIT:<UUID>") private final String id;
    private final ReviewHistoryOrigin origin;
    private final String actorRef;
    private final String action;
    private final Instant occurredAt;
    @Schema(nullable = true) private final ReviewAction decision;
    @Schema(nullable = true) private final UUID decisionId;
    @Schema(nullable = true) private final String feedback;
    @Schema(nullable = true) private final String note;
    @Schema(nullable = true, minimum = "1") private final Integer reviewRound;
    @Schema(nullable = true) private final DocumentState previousState;
    @Schema(nullable = true) private final DocumentState newState;
    @Schema(nullable = true) private final ReviewStage previousReviewStage;
    @Schema(nullable = true) private final ReviewStage newReviewStage;
    @Schema(nullable = true, minimum = "0") private final Long previousRevision;
    @Schema(nullable = true, minimum = "0") private final Long newRevision;
    @Schema(nullable = true, minimum = "1") private final Integer contentRevisionNo;
    @Schema(nullable = true) private final ContentProvenanceView contentProvenance;
}
