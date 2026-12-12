package com.livingdocs.document.dto.request;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewRequestException;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import tools.jackson.databind.JsonNode;

@Getter
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE, requiredProperties = {"content"})
public final class VersionContentPatch {
    @NotBlank
    @Schema(description = "Complete non-blank replacement, stored verbatim in the existing format. Maximum 262144 UTF-8 bytes. NUL is forbidden.")
    private final String content;

    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    public VersionContentPatch(@JsonProperty("content") JsonNode content) {
        this.content = DocumentDraftRequest.text(content, "content");
        DocumentDraftRequest.validateContent(this.content);
    }

    @JsonAnySetter
    public void rejectUnknownProperty(String name, JsonNode value) {
        throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "Unknown request field is not allowed.");
    }
}
