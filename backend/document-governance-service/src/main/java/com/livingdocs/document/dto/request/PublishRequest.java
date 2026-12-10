package com.livingdocs.document.dto.request;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewRequestException;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(name = "PublishRequest", type = "object", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public final class PublishRequest {
    @JsonAnySetter
    public void rejectProperty(String name, Object value) {
        throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "Publish request must be an empty object.");
    }
}
