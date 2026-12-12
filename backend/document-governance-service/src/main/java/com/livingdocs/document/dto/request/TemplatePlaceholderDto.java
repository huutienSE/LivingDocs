package com.livingdocs.document.dto.request;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import tools.jackson.databind.JsonNode;

@Getter
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public final class TemplatePlaceholderDto {
    @NotBlank
    @Size(min = 1, max = 100)
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 1, maxLength = 100)
    private final String name;

    @NotBlank
    @Size(min = 1, max = 100)
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 1, maxLength = 100)
    private final String codeEntityType;

    @NotBlank
    @Size(min = 1, max = 255)
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 1, maxLength = 255)
    private final String bindingPath;

    @NotNull
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final Boolean required;

    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    public TemplatePlaceholderDto(
            @JsonProperty("name") String name,
            @JsonProperty("codeEntityType") String codeEntityType,
            @JsonProperty("bindingPath") String bindingPath,
            @JsonProperty("required") Boolean required) {
        this.name = name == null ? null : name.strip();
        this.codeEntityType = codeEntityType == null ? null : codeEntityType.strip();
        this.bindingPath = bindingPath == null ? null : bindingPath.strip();
        this.required = required;
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, JsonNode value) {
        throw new IllegalArgumentException("Unexpected TemplatePlaceholderDto field: " + field);
    }
}
