package com.livingdocs.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

/** Commit summary returned by API-055 list mode. */
public record CommitSummaryView(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String sha,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String shortSha,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String messageHeadline,
        @Schema(nullable = true) String authorName,
        @Schema(nullable = true) String authorLogin,
        @Schema(nullable = true) Instant committedAt,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<String> parentShas) {
    public CommitSummaryView {
        parentShas = parentShas == null ? List.of() : List.copyOf(parentShas);
    }
}
