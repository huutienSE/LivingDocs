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
        requiredProperties = {"status", "expectedAuthzRevision", "reason"})
public final class PlatformTenantStatusRequest {
    public enum Status { ACTIVE, SUSPENDED }

    @NotNull
    private final Status status;

    @NotNull @PositiveOrZero
    @Schema(minimum = "0")
    private final Long expectedAuthzRevision;

    @NotNull @Size(min = 8, max = 500)
    private final String reason;

    @JsonCreator
    public PlatformTenantStatusRequest(@JsonProperty("status") JsonNode status,
            @JsonProperty("expectedAuthzRevision") JsonNode version, @JsonProperty("reason") JsonNode reason) {
        if (status == null || !status.isString()) throw new IllegalArgumentException("Invalid Tenant status");
        this.status = Status.valueOf(status.asString());
        if (version == null || !version.isIntegralNumber() || !version.canConvertToLong()
                || reason == null || !reason.isString()) {
            throw new IllegalArgumentException("Invalid version or reason");
        }
        this.expectedAuthzRevision = version.asLong();
        this.reason = reason.asString().strip();
    }

    @JsonAnySetter
    void rejectUnknownField(String name, JsonNode value) {
        throw new IllegalArgumentException("Unexpected administration request field");
    }
}
