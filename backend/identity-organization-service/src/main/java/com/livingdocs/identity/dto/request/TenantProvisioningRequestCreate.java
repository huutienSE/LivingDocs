package com.livingdocs.identity.dto.request;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import tools.jackson.databind.JsonNode;

@Getter
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public class TenantProvisioningRequestCreate {
    @NotBlank @Size(min = 1, max = 255)
    @Schema(type = "string", minLength = 1, maxLength = 255, requiredMode = Schema.RequiredMode.REQUIRED)
    private final String organizationName;

    @Size(max = 500)
    @Schema(type = "string", maxLength = 500, nullable = true)
    private final String purpose;

    @JsonCreator
    public TenantProvisioningRequestCreate(
            @JsonProperty("organizationName") JsonNode organizationName,
            @JsonProperty("purpose") JsonNode purpose) {
        this.organizationName = normalizedText(organizationName);
        this.purpose = normalizedText(purpose);
    }

    @JsonAnySetter
    void rejectUnknownField(String name, JsonNode value) {
        throw new IllegalArgumentException("Unexpected provisioning request field");
    }

    private static String normalizedText(JsonNode value) {
        if (value == null || value.isNull()) return null;
        if (!value.isString()) throw new IllegalArgumentException("Expected text");
        String text = value.asString().strip();
        if (text.indexOf('\0') >= 0) throw new IllegalArgumentException("Invalid text");
        return text.isEmpty() ? null : text;
    }
}
