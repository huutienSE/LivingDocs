package com.livingdocs.identity.dto.request;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.UUID;
import lombok.Getter;
import tools.jackson.databind.JsonNode;

@Getter
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public class PlatformTenantProvisionRequest {
    @NotNull
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, type = "string", format = "uuid")
    private final UUID approvedProvisionRequestId;

    @NotNull @PositiveOrZero
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0")
    private final Long expectedVersion;

    @JsonCreator
    public PlatformTenantProvisionRequest(
            @JsonProperty("approvedProvisionRequestId") JsonNode request,
            @JsonProperty("expectedVersion") JsonNode version) {
        if (request == null || !request.isString() || version == null
                || !version.isIntegralNumber() || !version.canConvertToLong()) {
            throw new IllegalArgumentException("Invalid provisioning request fields");
        }
        this.approvedProvisionRequestId = UUID.fromString(request.asString());
        if (!approvedProvisionRequestId.toString().equalsIgnoreCase(request.asString())) {
            throw new IllegalArgumentException("Invalid approved request ID");
        }
        this.expectedVersion = version.asLong();
    }

    @JsonAnySetter
    void rejectUnknownField(String field, JsonNode value) {
        throw new IllegalArgumentException("Unexpected provisioning request field");
    }
}
