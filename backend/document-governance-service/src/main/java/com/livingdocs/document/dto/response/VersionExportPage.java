package com.livingdocs.document.dto.response;

import java.util.List;

public record VersionExportPage(List<VersionExportView> items, int page, int size, long totalElements) {
    public VersionExportPage {
        items = List.copyOf(items);
    }
}
