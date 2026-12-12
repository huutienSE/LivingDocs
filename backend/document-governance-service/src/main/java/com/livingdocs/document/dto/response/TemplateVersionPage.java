package com.livingdocs.document.dto.response;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public class TemplateVersionPage {
    private UUID templateId;
    private List<Item> items;
    private int page;
    private int size;
    private long totalElements;

    @Getter
    @AllArgsConstructor
    public static class Item {
        private UUID templateVersionId;
        private int versionNo;
        private Instant publishedAt;
    }
}