package com.livingdocs.identity.dto.request;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import tools.jackson.databind.JsonNode;

@Getter
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public class PlatformProvisioningDecisionRequest {
    public enum Decision { APPROVE, REJECT }

    @NotNull
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private final Decision decision;

    @NotNull @Size(min = 8, max = 500)
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 8, maxLength = 500)
    private final String reason;

    @NotNull @PositiveOrZero
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0")
    private final Long expectedVersion;

    @JsonCreator
    public PlatformProvisioningDecisionRequest(@JsonProperty("decision") JsonNode decision,
            @JsonProperty("reason") JsonNode reason, @JsonProperty("expectedVersion") JsonNode expectedVersion) {
        if (decision == null || !decision.isString() || reason == null || !reason.isString()
                || expectedVersion == null || !expectedVersion.isIntegralNumber()
                || !expectedVersion.canConvertToLong()) {
            throw new IllegalArgumentException("Invalid provisioning decision fields");
        }
        this.decision = Decision.valueOf(decision.asString());
        this.reason = reason.asString().strip();
        if (this.reason.indexOf(0) >= 0) throw new IllegalArgumentException("Invalid reason");
        this.expectedVersion = expectedVersion.asLong();
    }

    @JsonAnySetter
    void rejectUnknownField(String name, JsonNode value) {
        throw new IllegalArgumentException("Unexpected provisioning decision field");
    }
}
