package com.livingdocs.document.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.net.URI;
import lombok.Getter;

@Getter
@Schema(requiredProperties = {"type", "title", "status", "detail", "instance", "code", "correlationId"})
public class DocumentDraftContentProblem {
    private URI type;
    private String title;
    private int status;
    private String detail;
    private URI instance;
    @Schema(allowableValues = {"INVALID_REQUEST", "INVALID_IF_MATCH", "UNAUTHENTICATED", "REVIEW_FORBIDDEN",
            "DOCUMENT_VERSION_NOT_FOUND", "METHOD_NOT_ALLOWED", "NOT_ACCEPTABLE", "STATE_TRANSITION_FORBIDDEN",
            "EDIT_SNAPSHOT_UNAVAILABLE", "CONCURRENT_REVIEW", "REVISION_CONFLICT", "UNSUPPORTED_MEDIA_TYPE",
            "PRECONDITION_REQUIRED", "PERSISTENCE_ERROR", "AUTHORIZATION_UNAVAILABLE"})
    private String code;
    private String correlationId;
}
