package com.livingdocs.document.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
@Schema(requiredProperties = {"collectionId", "workspaceId", "name", "status"})
public final class CollectionView {
    private final UUID collectionId;
    private final UUID workspaceId;
    private final String name;
    @Schema(allowableValues = "ACTIVE")
    private final String status;
}
