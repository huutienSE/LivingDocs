package com.livingdocs.document.dto.response;

import java.util.List;
import java.util.UUID;
import lombok.*;

@Getter @Setter @AllArgsConstructor
public class DocumentVersionPage {
    private UUID documentId;
    private List<DocumentVersionSummary> items;
    private int page;
    private int size;
    private long totalElements;
}
