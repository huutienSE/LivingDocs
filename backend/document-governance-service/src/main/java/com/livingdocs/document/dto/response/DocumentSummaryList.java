package com.livingdocs.document.dto.response;

import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter @AllArgsConstructor
public class DocumentSummaryList {
    private final List<DocumentDetailsView> items;
    private final int page;
    private final int size;
    private final long totalElements;
    private final int totalPages;
}
