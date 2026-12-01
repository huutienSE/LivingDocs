package com.livingdocs.document.controller;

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
    @ApiResponse(responseCode = "400", description = "Invalid ID or query", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
    @ApiResponse(responseCode = "403", description = "Document read permission required", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
    @ApiResponse(responseCode = "404", description = "Resource absent or outside scope", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
    @ApiResponse(responseCode = "405", description = "Method not allowed", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
    @ApiResponse(responseCode = "406", description = "Not acceptable", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
    @ApiResponse(responseCode = "500", description = "Persistence failure", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
    @ApiResponse(responseCode = "503", description = "Authorization unavailable", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
})
@RestController @RequiredArgsConstructor
public class DocumentReadController {
    private final DocumentReadService service;
    private final StaffReadAccessResolver authority;

    @GetMapping(value = "/api/v1/documents/{documentId}/versions", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api104_get", summary = "Document version summaries, newest first")
    @ApiResponse(responseCode = "200", description = "Paged version history", useReturnTypeSchema = true)
    public ResponseEntity<SuccessResponse<DocumentVersionPage>> versions(@PathVariable UUID documentId,
            @Valid @ParameterObject @ModelAttribute
            DocumentVersionsQuery query,
            @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        if (request.getParameterMap().entrySet().stream().anyMatch(e -> !java.util.Set.of("page", "size").contains(e.getKey())
                || e.getValue().length != 1 || e.getValue()[0].isBlank()))
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "Only single page/size parameters are accepted.");
        var view = service.versions(documentId, authority.resolve(jwt, (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE)), query);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(SuccessCode.DOCUMENT_VERSIONS_LOADED, view));
    }

    @GetMapping(value = "/api/v1/documents/{documentId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api101_get", summary = "Document metadata and latest version; current Published is deferred")
    @ApiResponse(responseCode = "200", description = "Scoped document metadata", useReturnTypeSchema = true)
    public ResponseEntity<SuccessResponse<DocumentDetailsView>> document(@PathVariable UUID documentId,
            @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        if (!request.getParameterMap().isEmpty()) throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "No query parameters accepted.");
        var view = service.document(documentId, authority.resolve(jwt, (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE)));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(SuccessCode.DOCUMENT_LOADED, view));
    }
}
