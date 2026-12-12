package com.livingdocs.document.dto.response;

import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.Setter;

@Getter @Setter @AllArgsConstructor
public class DocumentSummaryList {
    private List<DocumentDetailsView> items;
    private int page;
    private int size;
    private long totalElements;
    private int totalPages;
}
