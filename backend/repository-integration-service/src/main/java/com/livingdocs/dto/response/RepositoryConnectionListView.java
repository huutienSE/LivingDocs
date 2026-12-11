package com.livingdocs.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** Paginated list response data for API-048 (D02, D04, D06). */
public final class RepositoryConnectionListView {
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final List<RepositoryConnectionListItemView> items;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final int page;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final int size;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final long totalElements;

    public RepositoryConnectionListView(
            List<RepositoryConnectionListItemView> items,
            int page,
            int size,
            long totalElements) {
        this.items = items == null ? List.of() : List.copyOf(items);
        this.page = page;
        this.size = size;
        this.totalElements = totalElements;
    }

    public List<RepositoryConnectionListItemView> getItems() {
        return items;
    }

    public int getPage() {
        return page;
    }

    public int getSize() {
        return size;
    }

    public long getTotalElements() {
        return totalElements;
    }
}
