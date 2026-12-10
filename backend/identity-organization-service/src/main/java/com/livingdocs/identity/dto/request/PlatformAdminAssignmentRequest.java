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
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
        requiredProperties = {"assigned", "expectedVersion", "reason"})
public final class PlatformAdminAssignmentRequest {
    @NotNull
    private final Boolean assigned;

    @NotNull @PositiveOrZero
    @Schema(minimum = "0")
    private final Long expectedVersion;

    @NotNull @Size(min = 8, max = 500)
    private final String reason;

    @JsonCreator
    public PlatformAdminAssignmentRequest(@JsonProperty("assigned") JsonNode assigned,
            @JsonProperty("expectedVersion") JsonNode version, @JsonProperty("reason") JsonNode reason) {
        if (assigned == null || !assigned.isBoolean()) throw new IllegalArgumentException("Invalid assignment state");
        this.assigned = assigned.asBoolean();
        if (version == null || !version.isIntegralNumber() || !version.canConvertToLong()
                || reason == null || !reason.isString()) {
            throw new IllegalArgumentException("Invalid version or reason");
        }
        this.expectedVersion = version.asLong();
        this.reason = reason.asString().strip();
    }

    @JsonAnySetter
    void rejectUnknownField(String name, JsonNode value) {
        throw new IllegalArgumentException("Unexpected administration request field");
    }
}
