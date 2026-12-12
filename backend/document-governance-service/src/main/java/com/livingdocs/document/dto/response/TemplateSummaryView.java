package com.livingdocs.document.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
@Schema(requiredProperties = {"templateId", "scopeType", "scopeRef", "name", "documentType",
        "status", "latestVersionId", "latestVersionNo", "createdAt", "updatedAt"})
public final class TemplateSummaryView {
    private final UUID templateId;
    @Schema(allowableValues = {"TENANT", "WORKSPACE"})
    private final String scopeType;
    private final UUID scopeRef;
    private final String name;
    private final String documentType;
    private final String status;
    private final UUID latestVersionId;
    private final int latestVersionNo;
    private final Instant createdAt;
    private final Instant updatedAt;
}
