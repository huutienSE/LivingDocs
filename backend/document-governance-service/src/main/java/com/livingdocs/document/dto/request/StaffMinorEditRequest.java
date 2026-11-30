package com.livingdocs.document.dto.request;

import com.fasterxml.jackson.annotation.*;
import com.livingdocs.document.exception.*;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import lombok.Getter;
import tools.jackson.databind.JsonNode;

/** Coordinates are zero-based UTF-16 offsets in the original snapshot, end exclusive. */
@Getter
@Schema(additionalProperties=Schema.AdditionalPropertiesValue.FALSE, requiredProperties={"baseContentRevisionNo","corrections","reason"})
public final class StaffMinorEditRequest {
    @NotNull @Min(1) private final Integer baseContentRevisionNo;
    @NotNull @Size(min=1,max=20) private final List<@NotNull @Valid Correction> corrections;
    @NotBlank @Size(max=2000) @Pattern(regexp="[^\\x00]*") private final String reason;

    @JsonCreator
    public StaffMinorEditRequest(@JsonProperty("baseContentRevisionNo") JsonNode base,
            @JsonProperty("corrections") List<Correction> corrections, @JsonProperty("reason") JsonNode reason) {
        this.baseContentRevisionNo = integer(base);
        this.corrections = corrections == null ? null : Collections.unmodifiableList(new ArrayList<>(corrections));
        this.reason = string(reason);
    }

    @Getter
    @Schema(name="StaffTextCorrection",additionalProperties=Schema.AdditionalPropertiesValue.FALSE, requiredProperties={"startOffset","endOffset","expectedText","replacementText"})
    public static final class Correction {
        @NotNull @Min(0) private final Integer startOffset;
        @NotNull @Min(1) private final Integer endOffset;
        @NotBlank @Size(max=2000) private final String expectedText;
        @NotBlank @Size(max=2000) private final String replacementText;
        @JsonCreator
        public Correction(@JsonProperty("startOffset") JsonNode start, @JsonProperty("endOffset") JsonNode end,
                @JsonProperty("expectedText") JsonNode expected, @JsonProperty("replacementText") JsonNode replacement) {
            startOffset=integer(start); endOffset=integer(end); expectedText=string(expected); replacementText=string(replacement);
        }
    }
    private static String string(JsonNode n) {
        if(n==null || n.isNull())return null;
        if(!n.isString())throw invalid(); return n.asString();
    }
    private static Integer integer(JsonNode n) {
        if(n==null || n.isNull())return null;
        if(!n.isIntegralNumber() || !n.canConvertToInt())throw invalid(); return n.asInt();
    }
    private static ReviewRequestException invalid() { return new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST,"Correction fields have invalid JSON types."); }
}
