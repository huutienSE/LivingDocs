package com.livingdocs.document.dto.response;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.ReviewStage;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;
import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
@JsonPropertyOrder({"documentId", "versionId", "currentState", "currentReviewStage", "currentRevision",
        "items", "page", "size", "totalElements", "totalPages"})
@Schema(name = "ApprovalHistoryView", additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
        requiredProperties = {"documentId", "versionId", "currentState", "currentReviewStage", "currentRevision",
                "items", "page", "size", "totalElements", "totalPages"})
public class ApprovalHistoryView {
    private final UUID documentId;
    private final UUID versionId;
    private final DocumentState currentState;
    @Schema(nullable = true)
    private final ReviewStage currentReviewStage;
    @Schema(minimum = "0", format = "int64")
    private final long currentRevision;
    private final List<ApprovalHistoryItemView> items;
    @Schema(minimum = "0")
    private final int page;
    @Schema(minimum = "1")
    private final int size;
    @Schema(minimum = "0", format = "int64")
    private final long totalElements;
    @Schema(minimum = "0")
    private final int totalPages;
}
