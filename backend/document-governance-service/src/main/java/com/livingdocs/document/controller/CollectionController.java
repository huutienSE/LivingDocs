package com.livingdocs.document.controller;

import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.request.CollectionCreateRequest;
import com.livingdocs.document.dto.response.CollectionPage;
import com.livingdocs.document.dto.response.CollectionView;
import com.livingdocs.document.dto.response.ReviewProblem;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.model.SuccessCode;
import com.livingdocs.document.service.CollectionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(value = "/api/v1/workspaces/{workspaceId}/collections", produces = MediaType.APPLICATION_JSON_VALUE)
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "400", description = "Invalid request",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
@ApiResponse(responseCode = "401", description = "Unauthenticated",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
@ApiResponse(responseCode = "403", description = "Workspace or action not authorized",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
@ApiResponse(responseCode = "503", description = "Fresh authorization unavailable",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
@ApiResponse(responseCode = "500", description = "Unexpected persistence error",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
public class CollectionController {
    private final CollectionService collections;

    @GetMapping
    @Operation(operationId = "api131_get", summary = "List active Collections in a Workspace")
    @ApiResponse(responseCode = "200", description = "Active Collection page", useReturnTypeSchema = true,
            headers = @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")))
    public ResponseEntity<SuccessResponse<CollectionPage>> list(@PathVariable UUID workspaceId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @AuthenticationPrincipal Jwt actor, HttpServletRequest request) {
        var result = collections.list(workspaceId, page, size, actor, correlation(request));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.COLLECTIONS_LOADED, result));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api132_post", summary = "Create a Collection in a Workspace")
    @ApiResponse(responseCode = "201", description = "Collection and audit committed", useReturnTypeSchema = true,
            headers = @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")))
    @ApiResponse(responseCode = "409", description = "An active Collection already has the same normalized name",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
    @ApiResponse(responseCode = "415", description = "Unsupported media type",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
    public ResponseEntity<SuccessResponse<CollectionView>> create(@PathVariable UUID workspaceId,
            @Valid @RequestBody CollectionCreateRequest body, @AuthenticationPrincipal Jwt actor, HttpServletRequest request) {
        var result = collections.create(workspaceId, body, actor, correlation(request));
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.COLLECTION_CREATED, result));
    }

    private static String correlation(HttpServletRequest request) {
        return (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE);
    }
}
