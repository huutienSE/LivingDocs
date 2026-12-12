package com.livingdocs.document.controller;

import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.request.DocumentDraftRequest;
import com.livingdocs.document.dto.response.DocumentDraftCreatedResponse;
import com.livingdocs.document.dto.response.DocumentDraftProblem;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewRequestException;
import com.livingdocs.document.model.SuccessCode;
import com.livingdocs.document.service.DocumentDraftService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class DocumentDraftController {
    private static final String PROBLEM = MediaType.APPLICATION_PROBLEM_JSON_VALUE;
    private final DocumentDraftService service;

    @PostMapping(value = "/api/v1/documents/{documentId}/versions",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api105_post", summary = "Create a manual document draft")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Draft created or original creation replayed", useReturnTypeSchema = true,
                headers = {
                    @Header(name = "Location", schema = @Schema(type = "string", format = "uri-reference")),
                    @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")),
                    @Header(name = "X-Correlation-ID", schema = @Schema(type = "string"))
                }),
        @ApiResponse(responseCode = "400", description = "Invalid request", content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftProblem.class))),
        @ApiResponse(responseCode = "401", description = "Authentication required",
                headers = @Header(name = "WWW-Authenticate", schema = @Schema(type = "string", allowableValues = "Bearer")),
                content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftProblem.class))),
        @ApiResponse(responseCode = "403", description = "Author permission required", content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftProblem.class))),
        @ApiResponse(responseCode = "404", description = "Document, template version or source target not found in scope", content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftProblem.class))),
        @ApiResponse(responseCode = "406", description = "Not acceptable", content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftProblem.class))),
        @ApiResponse(responseCode = "409", description = "Stale source, missing repository binding, or idempotency or concurrency conflict", content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftProblem.class))),
        @ApiResponse(responseCode = "415", description = "Unsupported media type", content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftProblem.class))),
        @ApiResponse(responseCode = "422", description = "One or more source paths could not be verified at the resolved commit", content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftProblem.class))),
        @ApiResponse(responseCode = "500", description = "Persistence failure", content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftProblem.class))),
        @ApiResponse(responseCode = "503", description = "Authorization or source verification unavailable", content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftProblem.class)))
    })
    public ResponseEntity<SuccessResponse<DocumentDraftCreatedResponse>> createDraft(
            @PathVariable UUID documentId,
            @Parameter(required = true, description = "Scoped to operation, tenant, document and actor.",
                    schema = @Schema(type = "string", pattern = "^[A-Za-z0-9._:-]{1,128}$"))
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody DocumentDraftRequest body,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        if (!request.getParameterMap().isEmpty()) {
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "No query parameters accepted.");
        }
        String correlationId = (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE);
        var created = service.createDraft(documentId, idempotencyKey, body, jwt, correlationId);
        return ResponseEntity.created(URI.create("/api/v1/document-versions/" + created.getVersionId()))
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.DOCUMENT_DRAFT_CREATED, created));
    }
}
