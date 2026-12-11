package com.livingdocs.document.controller;

import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.request.DocumentCreateRequest;
import com.livingdocs.document.dto.response.DocumentCreateProblem;
import com.livingdocs.document.dto.response.DocumentCreatedResponse;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.model.SuccessCode;
import com.livingdocs.document.service.DocumentCreationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Public API-100 endpoint for creating a canonical document record in an active collection. */
@RestController
@RequestMapping("/api/v1/workspaces/{workspaceId}/documents")
@RequiredArgsConstructor
@Tag(name = "Documents")
public class DocumentCreateController {
    private final DocumentCreationService documentCreationService;

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(
            operationId = "api100_post",
            summary = "Create document",
            description = "LIV-164 API-100: Creates an ACTIVE canonical document inside an active collection "
                    + "after API-038 context lookup and fresh API-039 DOCUMENT_AUTHOR authorization.")
    @ApiResponses({
            @ApiResponse(
                    responseCode = "201",
                    description = "Document created or exact idempotent replay returned",
                    useReturnTypeSchema = true,
                    headers = {
                            @Header(
                                    name = "Location",
                                    description = "Canonical document resource path",
                                    schema = @Schema(type = "string", format = "uri-reference")),
                            @Header(
                                    name = "Cache-Control",
                                    schema = @Schema(type = "string", allowableValues = "no-store")),
                            @Header(name = "X-Correlation-ID", schema = @Schema(type = "string"))
                    }),
            @ApiResponse(
                    responseCode = "400",
                    description = "Invalid request body, header, or path parameter",
                    content = @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = DocumentCreateProblem.class))),
            @ApiResponse(
                    responseCode = "401",
                    description = "Missing or invalid authentication token",
                    headers = @Header(
                            name = "WWW-Authenticate",
                            schema = @Schema(type = "string", allowableValues = "Bearer")),
                    content = @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = DocumentCreateProblem.class))),
            @ApiResponse(
                    responseCode = "403",
                    description = "Missing fresh DOCUMENT_AUTHOR permission or replay scope mismatch",
                    content = @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = DocumentCreateProblem.class))),
            @ApiResponse(
                    responseCode = "404",
                    description = "Collection not found in workspace/tenant scope",
                    content = @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = DocumentCreateProblem.class))),
            @ApiResponse(
                    responseCode = "405",
                    description = "Method not allowed",
                    content = @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = DocumentCreateProblem.class))),
            @ApiResponse(
                    responseCode = "406",
                    description = "Response media type not acceptable",
                    content = @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = DocumentCreateProblem.class))),
            @ApiResponse(
                    responseCode = "409",
                    description = "Collection is not active or Idempotency-Key conflicts with another payload",
                    content = @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = DocumentCreateProblem.class))),
            @ApiResponse(
                    responseCode = "415",
                    description = "Request media type not supported",
                    content = @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = DocumentCreateProblem.class))),
            @ApiResponse(
                    responseCode = "500",
                    description = "Persistence failure; no changes were committed",
                    content = @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = DocumentCreateProblem.class))),
            @ApiResponse(
                    responseCode = "503",
                    description = "S01 authorization service unavailable",
                    content = @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = DocumentCreateProblem.class)))
    })
    public ResponseEntity<SuccessResponse<DocumentCreatedResponse>> createDocument(
            @PathVariable UUID workspaceId,
            @Parameter(
                    required = true,
                    description = "Client-supplied idempotency key scoped per tenant, actor, workspace, and operation.",
                    schema = @Schema(type = "string", pattern = "^[A-Za-z0-9._:-]{1,128}$"))
            @RequestHeader(name = "Idempotency-Key", required = false)
                    String idempotencyKey,
            @Valid @RequestBody DocumentCreateRequest request,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest httpRequest) {
        String correlationId = (String) httpRequest.getAttribute(RequestCorrelationFilter.ATTRIBUTE);
        DocumentCreatedResponse created = documentCreationService.createDocument(
                workspaceId, idempotencyKey, request, jwt, correlationId);
        return ResponseEntity.created(URI.create("/api/v1/documents/" + created.getDocumentId()))
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.DOCUMENT_CREATED, created));
    }
}
