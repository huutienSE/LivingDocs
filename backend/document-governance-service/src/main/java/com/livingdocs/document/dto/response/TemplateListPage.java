package com.livingdocs.document.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import lombok.Getter;

@Getter
@Schema(requiredProperties = {"items", "page", "size", "totalElements", "totalPages"})
public final class TemplateListPage {
    private final List<TemplateSummaryView> items;
    private final int page;
    private final int size;
    private final long totalElements;
    private final int totalPages;

    public TemplateListPage(List<TemplateSummaryView> items, int page, int size, long totalElements) {
        this.items = items == null ? List.of() : List.copyOf(items);
        this.page = page;
        this.size = size;
        this.totalElements = totalElements;
        this.totalPages = size <= 0 ? 0 : (int) Math.ceil((double) totalElements / size);
    }
}
