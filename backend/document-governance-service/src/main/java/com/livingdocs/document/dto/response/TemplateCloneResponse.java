package com.livingdocs.document.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
@Schema(requiredProperties = {
        "templateId", "workspaceId", "name", "status", "versionNo"
})
public final class TemplateCloneResponse {
    private final UUID templateId;
    private final UUID workspaceId;
    private final String name;

    @Schema(allowableValues = "DRAFT")
    private final String status;

    private final int versionNo;
}
