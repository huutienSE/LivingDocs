package com.livingdocs.document.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.net.URI;
import lombok.Getter;

/** Documents RFC 9457 Problem Details codes returned by API-100. */
@Getter
@Schema(
        name = "DocumentCreateProblem",
        requiredProperties = {"type", "title", "status", "detail", "instance", "code", "correlationId"})
public class DocumentCreateProblem {
    private URI type;
    private String title;
    private int status;
    private String detail;
    private URI instance;

    @Schema(allowableValues = {
            "INVALID_REQUEST",
            "UNAUTHENTICATED",
            "DOCUMENT_CREATION_FORBIDDEN",
            "COLLECTION_NOT_FOUND",
            "METHOD_NOT_ALLOWED",
            "NOT_ACCEPTABLE",
            "COLLECTION_NOT_ACTIVE",
            "IDEMPOTENCY_CONFLICT",
            "UNSUPPORTED_MEDIA_TYPE",
            "PERSISTENCE_ERROR",
            "AUTHORIZATION_UNAVAILABLE"
    })
    private String code;

    private String correlationId;
}
