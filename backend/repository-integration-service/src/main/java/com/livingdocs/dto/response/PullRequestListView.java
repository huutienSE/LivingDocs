package com.livingdocs.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

/** Paginated pull request list returned by API-053. */
public record PullRequestListView(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID repositoryConnectionId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String state,
        int page,
        int size,
        boolean hasMore,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<PullRequestSummaryView> items) {
    public PullRequestListView {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
