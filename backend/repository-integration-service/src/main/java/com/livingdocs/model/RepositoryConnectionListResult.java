package com.livingdocs.model;

import java.util.List;
import java.util.Objects;

/** Exact-count paginated repository connection query result before D02 DTO projection. */
public final class RepositoryConnectionListResult {
    private final RepositoryConnectionAccessLevel accessLevel;
    private final List<RepositoryConnectionListRecord> items;
    private final int page;
    private final int size;
    private final long totalElements;

    public RepositoryConnectionListResult(
            RepositoryConnectionAccessLevel accessLevel,
            List<RepositoryConnectionListRecord> items,
            int page,
            int size,
            long totalElements) {
        this.accessLevel = Objects.requireNonNull(accessLevel, "accessLevel");
        this.items = items == null ? List.of() : List.copyOf(items);
        this.page = page;
        this.size = size;
        this.totalElements = totalElements;
    }

    public RepositoryConnectionAccessLevel getAccessLevel() {
        return accessLevel;
    }

    public List<RepositoryConnectionListRecord> getItems() {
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
