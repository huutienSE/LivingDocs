package com.livingdocs.document.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.net.URI;
import lombok.Getter;

@Getter
@Schema(requiredProperties = {"type", "title", "status", "detail", "instance", "code", "correlationId"})
public class DocumentDraftProblem {
    private URI type;
    private String title;
    private int status;
    private String detail;
    private URI instance;
    @Schema(allowableValues = {"INVALID_REQUEST", "UNAUTHENTICATED", "REVIEW_FORBIDDEN",
            "DOCUMENT_NOT_FOUND", "SOURCE_TARGET_NOT_FOUND", "TEMPLATE_VERSION_NOT_FOUND", "NOT_ACCEPTABLE",
            "IDEMPOTENCY_CONFLICT", "STALE_SHA", "DOCUMENT_SOURCE_REQUIRED", "CONCURRENT_REVIEW",
            "UNSUPPORTED_MEDIA_TYPE", "PERSISTENCE_ERROR", "AUTHORIZATION_UNAVAILABLE", "SOURCE_RESOLVE_UNAVAILABLE"})
    private String code;
    private String correlationId;
}
