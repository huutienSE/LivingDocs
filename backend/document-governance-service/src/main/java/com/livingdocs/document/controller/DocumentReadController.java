package com.livingdocs.document.controller;

import tools.jackson.databind.json.JsonMapper;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import java.util.Objects;
import com.livingdocs.document.dto.request.DocumentVersionsQuery;
import org.springdoc.core.annotations.ParameterObject;
import jakarta.validation.Valid;
import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.response.*;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.model.SuccessCode;
import com.livingdocs.document.security.StaffReadAccessResolver;
import com.livingdocs.document.service.DocumentReadService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.media.*;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@ApiResponses({
    @ApiResponse(responseCode = "400", description = "Invalid ID or query", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = DocumentReadProblem.class))),
    @ApiResponse(responseCode = "403", description = "Document read permission required", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = DocumentReadProblem.class))),
    @ApiResponse(responseCode = "406", description = "Not acceptable", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = DocumentReadProblem.class))),
    @ApiResponse(responseCode = "500", description = "Persistence failure", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = DocumentReadProblem.class))),
    @ApiResponse(responseCode = "503", description = "Authorization unavailable", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = DocumentReadProblem.class)))
})
@RestController @RequiredArgsConstructor
public class DocumentReadController {
    private final DocumentReadService service;
    private final StaffReadAccessResolver authority;
    private final JsonMapper json;

    @GetMapping(value = "/api/v1/document-versions/{versionId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api106_get", summary = "Exact document version and its latest persisted content")
    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = DocumentReadProblem.class)))
    @ApiResponse(responseCode = "404", description = "Resource absent or outside scope", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = DocumentReadProblem.class)))
    @Parameter(name = "If-None-Match", in = ParameterIn.HEADER,
            schema = @Schema(type = "string"), description = "Complete representation ETag; authorization is checked before 304")
    @ApiResponse(responseCode = "200", description = "Scoped version content", useReturnTypeSchema = true, headers = {@Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")), @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), @Header(name = "ETag", schema = @Schema(type = "string"))})
    @ApiResponse(responseCode = "405", description = "Method not allowed", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = DocumentReadProblem.class)))
    @ApiResponse(responseCode = "304", description = "Representation unchanged after authorization", content = @Content, headers = {@Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")), @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), @Header(name = "ETag", schema = @Schema(type = "string"))})
    public ResponseEntity<SuccessResponse<DocumentVersionDetailsView>> version(@PathVariable UUID versionId,
            @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        if (!request.getParameterMap().isEmpty()) throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "No query parameters accepted.");
        var view = service.version(versionId, authority.resolve(jwt, (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE)));
        var body = SuccessResponse.of(SuccessCode.DOCUMENT_VERSION_LOADED, view);
        String etag = VersionEtags.formatContext(versionId, view.getRevision(), json.writeValueAsBytes(body));
        if ("*".equals(Objects.toString(request.getHeader(HttpHeaders.IF_NONE_MATCH), "").trim()))
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(etag).cacheControl(CacheControl.noStore()).build();
        return ResponseEntity.ok().eTag(etag).cacheControl(CacheControl.noStore()).body(body);
    }

    @GetMapping(value = "/api/v1/documents/{documentId}/versions", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api104_get", summary = "Document version summaries, newest first")
    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = DocumentReadProblem.class)))
    @ApiResponse(responseCode = "404", description = "Resource absent or outside scope", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = DocumentReadProblem.class)))
    @ApiResponse(responseCode = "200", description = "Paged version history", useReturnTypeSchema = true, headers = {@Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")), @Header(name = "X-Correlation-ID", schema = @Schema(type = "string"))})
    public ResponseEntity<SuccessResponse<DocumentVersionPage>> versions(@PathVariable UUID documentId,
            @Valid @ParameterObject @ModelAttribute
            DocumentVersionsQuery query,
            @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        requirePageParameters(request);
        var view = service.versions(documentId, authority.resolve(jwt, (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE)), query);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(SuccessCode.DOCUMENT_VERSIONS_LOADED, view));
    }

    @GetMapping(value = "/api/v1/document-versions/{versionId}/evidence", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api108_get", summary = "Persisted evidence for the exact document version")
    @ApiResponse(responseCode = "404", description = "Resource absent or outside scope", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = DocumentReadProblem.class)))
    @ApiResponse(responseCode = "200", description = "Paged version evidence", useReturnTypeSchema = true,
            headers = {@Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")),
                       @Header(name = "X-Correlation-ID", schema = @Schema(type = "string"))})
    @ApiResponse(responseCode = "401", description = "Authentication required",
            headers = @Header(name = "WWW-Authenticate", schema = @Schema(type = "string", allowableValues = "Bearer")),
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = DocumentReadProblem.class)))
    @ApiResponse(responseCode = "405", description = "Method not allowed",
            headers = @Header(name = "Allow", schema = @Schema(type = "string")),
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = DocumentReadProblem.class)))
    public ResponseEntity<SuccessResponse<DocumentEvidenceView>> evidence(@PathVariable UUID versionId,
            @Valid @ParameterObject @ModelAttribute DocumentVersionsQuery query,
            @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        requirePageParameters(request);
        var view = service.evidence(versionId, authority.resolve(jwt, (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE)), query);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.DOCUMENT_EVIDENCE_LOADED, view));
    }

    @GetMapping(value = "/api/v1/workspaces/{workspaceId}/documents", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api099_get", summary = "List documents in a workspace")
    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = DocumentReadProblem.class)))
    @ApiResponse(responseCode = "200", description = "Paged workspace documents", useReturnTypeSchema = true, headers = {@Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")), @Header(name = "X-Correlation-ID", schema = @Schema(type = "string"))})
    public ResponseEntity<SuccessResponse<DocumentSummaryList>> workspaceDocuments(@PathVariable UUID workspaceId,
            @Valid @ParameterObject @ModelAttribute DocumentVersionsQuery query,
            @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        requirePageParameters(request);
        var view = service.workspaceDocuments(workspaceId, authority.resolve(jwt, (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE)), query);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(SuccessCode.WORKSPACE_DOCUMENTS_LOADED, view));
    }

    @GetMapping(value = "/api/v1/documents/{documentId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api101_get", summary = "Document metadata and latest version; current Published is deferred")
    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = DocumentReadProblem.class)))
    @ApiResponse(responseCode = "404", description = "Resource absent or outside scope", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = DocumentReadProblem.class)))
    @ApiResponse(responseCode = "200", description = "Scoped document metadata", useReturnTypeSchema = true, headers = {@Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")), @Header(name = "X-Correlation-ID", schema = @Schema(type = "string"))})
    public ResponseEntity<SuccessResponse<DocumentDetailsView>> document(@PathVariable UUID documentId,
            @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        if (!request.getParameterMap().isEmpty()) throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "No query parameters accepted.");
        var view = service.document(documentId, authority.resolve(jwt, (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE)));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(SuccessCode.DOCUMENT_LOADED, view));
    }
    private static void requirePageParameters(HttpServletRequest request) {
        if (request.getParameterMap().entrySet().stream().anyMatch(e -> !java.util.Set.of("page", "size").contains(e.getKey())
                || e.getValue().length != 1 || e.getValue()[0].isBlank()))
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "Only single page/size parameters are accepted.");
    }
}
