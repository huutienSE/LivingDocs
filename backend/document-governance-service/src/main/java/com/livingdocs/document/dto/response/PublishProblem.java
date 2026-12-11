package com.livingdocs.document.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.net.URI;
import lombok.Getter;

/** Describes the RFC 9457 body produced by the shared error handlers for Publish. */
@Getter
@Schema(requiredProperties = {"type", "title", "status", "detail", "instance", "code", "correlationId"})
public class PublishProblem {
    private URI type;
    private String title;
    private int status;
    private String detail;
    private URI instance;
    @Schema(allowableValues = {"UNAUTHENTICATED", "PUBLISH_FORBIDDEN", "DOCUMENT_VERSION_NOT_FOUND",
            "INVALID_REQUEST", "INVALID_IF_MATCH", "NOT_ACCEPTABLE", "UNSUPPORTED_MEDIA_TYPE",
            "STATE_TRANSITION_FORBIDDEN", "SOURCE_CHANGED_REVALIDATION_REQUIRED", "IDEMPOTENCY_CONFLICT",
            "REVISION_CONFLICT", "SOURCE_EVIDENCE_INSUFFICIENT", "PRECONDITION_REQUIRED",
            "PERSISTENCE_ERROR", "AUTHORIZATION_UNAVAILABLE", "SOURCE_VALIDATION_UNAVAILABLE", "PUBLISH_BUSY"})
    private String code;
    private String correlationId;
}
