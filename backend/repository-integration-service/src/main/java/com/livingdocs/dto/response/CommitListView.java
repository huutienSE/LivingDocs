package com.livingdocs.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

/** Paginated commit list returned by API-055 when sha query param is omitted. */
public record CommitListView(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID repositoryConnectionId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String ref,
        int page,
        int size,
        boolean hasMore,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<CommitSummaryView> items) {
    public CommitListView {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
