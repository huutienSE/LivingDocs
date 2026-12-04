package com.livingdocs.document.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.net.URI;
import lombok.Getter;

/** Read-specific Problem schema preserves the existing Submit/Staff error contract. */
@Getter
@Schema(name = "DocumentReadProblem", requiredProperties = {"type", "title", "status", "detail", "instance", "code", "correlationId"})
public class DocumentReadProblem {
    private URI type;
    private String title;
    private int status;
    private String detail;
    private URI instance;
    @Schema(allowableValues = {"INVALID_REQUEST", "UNAUTHENTICATED", "REVIEW_FORBIDDEN",
            "DOCUMENT_NOT_FOUND", "DOCUMENT_VERSION_NOT_FOUND", "AUTHORIZATION_UNAVAILABLE",
            "METHOD_NOT_ALLOWED", "NOT_ACCEPTABLE", "PERSISTENCE_ERROR"})
    private String code;
    private String correlationId;
}
