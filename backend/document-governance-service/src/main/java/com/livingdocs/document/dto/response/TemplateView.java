package com.livingdocs.document.dto.response;

import com.livingdocs.document.dto.request.TemplatePlaceholderDto;
import com.livingdocs.document.dto.request.TemplateSectionDto;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.Getter;

@Getter
@Schema(requiredProperties = {"templateId", "scopeType", "scopeRef", "name", "documentType",
        "status", "versionId", "versionNo", "structureRef", "sections", "placeholders",
        "formattingRules", "createdAt", "updatedAt"})
public final class TemplateView {
    private final UUID templateId;
    @Schema(allowableValues = {"TENANT", "WORKSPACE"})
    private final String scopeType;
    private final UUID scopeRef;
    private final String name;
    private final String documentType;
    private final String status;
    private final UUID versionId;
    private final int versionNo;
    private final String structureRef;
    private final List<TemplateSectionDto> sections;
    private final List<TemplatePlaceholderDto> placeholders;
    private final Map<String, Object> formattingRules;
    private final Instant publishedAt;
    private final Instant createdAt;
    private final Instant updatedAt;

    public TemplateView(
            UUID templateId, String scopeType, UUID scopeRef, String name, String documentType, String status,
            UUID versionId, int versionNo, String structureRef,
            List<TemplateSectionDto> sections, List<TemplatePlaceholderDto> placeholders,
            Map<String, Object> formattingRules, Instant publishedAt, Instant createdAt, Instant updatedAt) {
        this.templateId = templateId;
        this.scopeType = scopeType;
        this.scopeRef = scopeRef;
        this.name = name;
        this.documentType = documentType;
        this.status = status;
        this.versionId = versionId;
        this.versionNo = versionNo;
        this.structureRef = structureRef;
        this.sections = sections == null ? List.of() : List.copyOf(sections);
        this.placeholders = placeholders == null ? List.of() : List.copyOf(placeholders);
        this.formattingRules = formattingRules == null ? Map.of() : Map.copyOf(formattingRules);
        this.publishedAt = publishedAt;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }
}
