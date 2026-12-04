package com.livingdocs.document.dto.request;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import lombok.Getter;
import tools.jackson.databind.JsonNode;
import com.livingdocs.document.exception.ReviewRequestException;
import com.livingdocs.document.exception.ReviewErrorCode;

/** Feedback only. Identity, timestamp, workflow transitions and classification are not client fields. */
@Getter
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE, requiredProperties = "message")
public final class ReviewCommentCreate {
    @Size(max = 255)
    @Pattern(regexp = "(?Us).*\\S.*")
    @Pattern(regexp = "[^\\x00]*")
    @Schema(nullable = true, maxLength = 255, description = "Optional nonblank opaque section reference, stored verbatim. Existence/current validity is not certified; no remapping.")
    private final String sectionRef;

    @NotBlank @Size(max = 10000) @Pattern(regexp = "[^\\x00]*")
    @Schema(minLength = 1, maxLength = 10000, description = "Nonblank feedback, stored verbatim. A request for changes is feedback only; it does not return the version to Draft.")
    private final String message;

    @JsonCreator
    public ReviewCommentCreate(@JsonProperty("sectionRef") JsonNode sectionRef, @JsonProperty("message") JsonNode message) {
        this.sectionRef = string(sectionRef);
        this.message = string(message);
    }

    private static String string(JsonNode node) {
        if (node == null || node.isNull()) return null;
        if (!node.isString()) throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "Comment fields must be strings.");
        return node.asString();
    }
}
