package com.livingdocs.document.dto.request;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import tools.jackson.databind.JsonNode;

@Getter
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public final class TemplateCloneRequest {
    @NotBlank
    @Size(min = 1, max = 255)
    @Pattern(regexp = "[^\\p{Cc}]*")
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 1, maxLength = 255)
    private final String name;

    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    public TemplateCloneRequest(@JsonProperty("name") JsonNode name) {
        if (name == null || !name.isString()) {
            throw new IllegalArgumentException("Template name must be a string");
        }
        this.name = name.asString().strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, JsonNode value) {
        throw new IllegalArgumentException("Unexpected Template request field");
    }
}
