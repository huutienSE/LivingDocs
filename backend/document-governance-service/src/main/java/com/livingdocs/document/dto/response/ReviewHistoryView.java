package com.livingdocs.document.dto.response;

import com.livingdocs.document.model.*;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;
import lombok.Builder;
import lombok.Getter;

@Getter @Builder
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
        requiredProperties = {"versionId", "documentId", "state", "reviewStage", "revision", "items", "page", "size", "totalElements"})
public class ReviewHistoryView {
    private final UUID versionId;
    private final UUID documentId;
    private final DocumentState state;
    @Schema(nullable = true) private final ReviewStage reviewStage;
    @Schema(minimum = "0", format = "int64") private final long revision;
    private final List<ReviewHistoryItem> items;
    @Schema(minimum = "0") private final int page;
    @Schema(minimum = "1") private final int size;
    @Schema(minimum = "0", format = "int64") private final long totalElements;
}
