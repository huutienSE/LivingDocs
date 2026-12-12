package com.livingdocs.document.dto.request;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import tools.jackson.databind.JsonNode;

@Getter
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public final class TemplateSectionDto {
    @NotBlank
    @Size(min = 1, max = 100)
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 1, maxLength = 100)
    private final String key;

    @NotBlank
    @Size(min = 1, max = 200)
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 1, maxLength = 200)
    private final String title;

    @NotNull
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final Boolean required;

    @Size(max = 1000)
    private final String description;

    @NotNull
    @Min(0)
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0")
    private final Integer order;

    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    public TemplateSectionDto(
            @JsonProperty("key") String key,
            @JsonProperty("title") String title,
            @JsonProperty("required") Boolean required,
            @JsonProperty("description") String description,
            @JsonProperty("order") Integer order) {
        this.key = key == null ? null : key.strip();
        this.title = title == null ? null : title.strip();
        this.required = required;
        this.description = description == null ? null : description.strip();
        this.order = order;
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, JsonNode value) {
        throw new IllegalArgumentException("Unexpected TemplateSectionDto field: " + field);
    }
}
