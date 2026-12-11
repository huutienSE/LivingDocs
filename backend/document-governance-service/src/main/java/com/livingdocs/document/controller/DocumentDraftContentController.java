package com.livingdocs.document.controller;

import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.request.VersionContentPatch;
import com.livingdocs.document.dto.response.DocumentDraftContentProblem;
import com.livingdocs.document.dto.response.ReviewResponse;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewRequestException;
import com.livingdocs.document.model.SuccessCode;
import com.livingdocs.document.service.DocumentDraftContentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class DocumentDraftContentController {
    private static final String PROBLEM = MediaType.APPLICATION_PROBLEM_JSON_VALUE;
    private final DocumentDraftContentService service;

    @PatchMapping(value = "/api/v1/document-versions/{versionId}/content",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api107_patch", summary = "Replace the content of a document draft")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Draft content updated or unchanged", useReturnTypeSchema = true,
                headers = {
                    @Header(name = "ETag", schema = @Schema(type = "string")),
                    @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")),
                    @Header(name = "X-Correlation-ID", schema = @Schema(type = "string"))
                }),
        @ApiResponse(responseCode = "400", description = "Invalid request or If-Match",
                content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftContentProblem.class))),
        @ApiResponse(responseCode = "401", description = "Authentication required",
                headers = @Header(name = "WWW-Authenticate", schema = @Schema(type = "string", allowableValues = "Bearer")),
                content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftContentProblem.class))),
        @ApiResponse(responseCode = "403", description = "Author permission required",
                content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftContentProblem.class))),
        @ApiResponse(responseCode = "404", description = "Version missing or inaccessible",
                content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftContentProblem.class))),
        @ApiResponse(responseCode = "405", description = "Method not allowed",
                headers = @Header(name = "Allow", schema = @Schema(type = "string")),
                content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftContentProblem.class))),
        @ApiResponse(responseCode = "406", description = "Not acceptable",
                content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftContentProblem.class))),
        @ApiResponse(responseCode = "409", description = "Draft state, content snapshot or concurrency conflict",
                content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftContentProblem.class))),
        @ApiResponse(responseCode = "412", description = "If-Match version or revision mismatch",
                content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftContentProblem.class))),
        @ApiResponse(responseCode = "415", description = "Unsupported media type",
                content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftContentProblem.class))),
        @ApiResponse(responseCode = "428", description = "If-Match required",
                content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftContentProblem.class))),
        @ApiResponse(responseCode = "500", description = "Persistence failure",
                content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftContentProblem.class))),
        @ApiResponse(responseCode = "503", description = "Authorization unavailable",
                content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = DocumentDraftContentProblem.class)))
    })
    public ResponseEntity<SuccessResponse<ReviewResponse>> edit(
            @PathVariable UUID versionId,
            @Parameter(required = true, description = "Strong version ETag for this version. Checks the embedded revision.")
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody VersionContentPatch patch,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        if (!request.getParameterMap().isEmpty()) {
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "No query parameters accepted.");
        }
        long revision = VersionEtags.require(versionId, ifMatch);
        String correlationId = (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE);
        var result = service.edit(versionId, revision, patch, jwt, correlationId);
        var code = result.changed() ? SuccessCode.DOCUMENT_DRAFT_CONTENT_UPDATED
                : SuccessCode.DOCUMENT_DRAFT_CONTENT_UNCHANGED;
        return ResponseEntity.ok().eTag(VersionEtags.format(versionId, result.version().getRevision()))
                .cacheControl(CacheControl.noStore()).body(SuccessResponse.of(code, result.version()));
    }
}
