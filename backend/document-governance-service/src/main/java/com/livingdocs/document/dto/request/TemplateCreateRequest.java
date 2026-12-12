package com.livingdocs.document.dto.request;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import lombok.Getter;
import tools.jackson.databind.JsonNode;

@Getter
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public final class TemplateCreateRequest {
    @NotBlank
    @Size(min = 1, max = 255)
    @Pattern(regexp = "[^\\p{Cc}]*")
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 1, maxLength = 255)
    private final String name;

    @NotBlank
    @Size(min = 1, max = 100)
    @Pattern(regexp = "[^\\p{Cc}]*")
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 1, maxLength = 100)
    private final String documentType;

    @Size(max = 500)
    private final String structureRef;

    @Valid
    private final List<TemplateSectionDto> sections;

    @Valid
    private final List<TemplatePlaceholderDto> placeholders;

    private final Map<String, Object> formattingRules;

    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    public TemplateCreateRequest(
            @JsonProperty("name") String name,
            @JsonProperty("documentType") String documentType,
            @JsonProperty("structureRef") String structureRef,
            @JsonProperty("sections") List<TemplateSectionDto> sections,
            @JsonProperty("placeholders") List<TemplatePlaceholderDto> placeholders,
            @JsonProperty("formattingRules") Map<String, Object> formattingRules) {
        this.name = name == null ? null : name.strip();
        this.documentType = documentType == null ? null : documentType.strip();
        this.structureRef = structureRef == null ? null : structureRef.strip();
        this.sections = sections == null ? List.of() : List.copyOf(sections);
        this.placeholders = placeholders == null ? List.of() : List.copyOf(placeholders);
        this.formattingRules = formattingRules == null ? Map.of() : Map.copyOf(formattingRules);
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, JsonNode value) {
        throw new IllegalArgumentException("Unexpected TemplateCreateRequest field: " + field);
    }
}
