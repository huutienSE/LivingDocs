package com.livingdocs.document.dto.request;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.livingdocs.document.model.ManagerDecisionAction;
import com.livingdocs.document.model.ManagerDecisionCommand;
import com.livingdocs.document.validation.UniqueEvidenceRefs;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import lombok.EqualsAndHashCode;
import lombok.Getter;

@Getter
@EqualsAndHashCode
@Schema(name = "ManagerDecisionRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public final class ManagerDecisionRequest {
    public static final int MAX_EVIDENCE_REFS = ManagerDecisionCommand.MAX_EVIDENCE_REFS;

    @NotNull
    private final ManagerDecisionAction decision;

    @Schema(nullable = true, description = "Required and nonblank for RETURN_TO_STAFF, RETURN_TO_DEVELOPER and REJECT; stored verbatim.")
    private final String reason;

    @Size(max = MAX_EVIDENCE_REFS)
    @UniqueEvidenceRefs
    @ArraySchema(arraySchema = @Schema(nullable = true), maxItems = MAX_EVIDENCE_REFS, uniqueItems = true,
            schema = @Schema(type = "string", format = "uuid"))
    private final List<@NotNull UUID> evidenceRefs;

    @JsonCreator
    public ManagerDecisionRequest(@JsonProperty("decision") ManagerDecisionAction decision,
                                  @JsonProperty("reason") String reason,
                                  @JsonProperty("evidenceRefs") List<UUID> evidenceRefs) {
        this.decision = decision;
        this.reason = reason;
        this.evidenceRefs = evidenceRefs == null ? List.of()
                : Collections.unmodifiableList(new ArrayList<>(evidenceRefs));
    }
}
