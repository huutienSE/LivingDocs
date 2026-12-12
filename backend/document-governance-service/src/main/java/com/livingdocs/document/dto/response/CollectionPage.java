package com.livingdocs.document.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
@Schema(requiredProperties = {"items", "page", "size", "totalElements"})
public final class CollectionPage {
    private final List<CollectionView> items;
    @Schema(minimum = "0")
    private final int page;
    @Schema(minimum = "1", maximum = "100")
    private final int size;
    @Schema(minimum = "0")
    private final long totalElements;
}
