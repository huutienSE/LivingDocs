package com.livingdocs.document.dto.request;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import lombok.Getter;
import tools.jackson.databind.JsonNode;

@Getter
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public final class TemplatePatchRequest {
    @Size(min = 1, max = 255)
    @Pattern(regexp = "[^\\p{Cc}]*")
    private final String name;

    @Size(min = 1, max = 100)
    @Pattern(regexp = "[^\\p{Cc}]*")
    private final String documentType;

    @Size(min = 1, max = 500)
    private final String structureRef;

    @Valid
    private final List<TemplateSectionDto> sections;

    @Valid
    private final List<TemplatePlaceholderDto> placeholders;

    private final Map<String, Object> formattingRules;

    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    public TemplatePatchRequest(
            @JsonProperty("name") String name,
            @JsonProperty("documentType") String documentType,
            @JsonProperty("structureRef") String structureRef,
            @JsonProperty("sections") List<TemplateSectionDto> sections,
            @JsonProperty("placeholders") List<TemplatePlaceholderDto> placeholders,
            @JsonProperty("formattingRules") Map<String, Object> formattingRules) {
        if (name != null && name.isBlank()) throw new IllegalArgumentException("Template name must not be blank");
        if (documentType != null && documentType.isBlank()) throw new IllegalArgumentException("Template documentType must not be blank");
        if (structureRef != null && structureRef.isBlank()) throw new IllegalArgumentException("Template structureRef must not be blank");
        this.name = name == null ? null : name.strip();
        this.documentType = documentType == null ? null : documentType.strip();
        this.structureRef = structureRef == null ? null : structureRef.strip();
        this.sections = sections == null ? null : List.copyOf(sections);
        this.placeholders = placeholders == null ? null : List.copyOf(placeholders);
        this.formattingRules = formattingRules == null ? null : Map.copyOf(formattingRules);
        if (this.name == null && this.documentType == null && this.structureRef == null
                && this.sections == null && this.placeholders == null && this.formattingRules == null) {
            throw new IllegalArgumentException("Template patch request must include at least one field");
        }
    }

    public boolean hasVersionedContentChange() {
        return structureRef != null || sections != null || placeholders != null || formattingRules != null;
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, JsonNode value) {
        throw new IllegalArgumentException("Unexpected TemplatePatchRequest field: " + field);
    }
}
