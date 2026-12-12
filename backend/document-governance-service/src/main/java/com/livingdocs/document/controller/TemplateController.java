package com.livingdocs.document.controller;

import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.request.TemplateCreateRequest;
import com.livingdocs.document.dto.request.TemplatePatchRequest;
import com.livingdocs.document.dto.response.ReviewProblem;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.dto.response.TemplateListPage;
import com.livingdocs.document.dto.response.TemplateView;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewRequestException;
import com.livingdocs.document.model.SuccessCode;
import com.livingdocs.document.security.StaffReadAccessResolver;
import com.livingdocs.document.service.TemplateService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "400", description = "Invalid request",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
@ApiResponse(responseCode = "401", description = "Unauthenticated",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
@ApiResponse(responseCode = "403", description = "Template operation not authorized",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
@ApiResponse(responseCode = "500", description = "Unexpected persistence error",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
@ApiResponse(responseCode = "503", description = "Authorization unavailable",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
public class TemplateController {
    private static final Set<String> LIST_QUERY_PARAMS = Set.of("page", "size", "kind");

    private final TemplateService service;
    private final StaffReadAccessResolver authority;

    /**
     * API-138: Lists active WORKSPACE and shared TENANT templates with optional kind filter.
     * Flow: JWT -> StaffReadAccessResolver.resolve -> TemplateServiceImpl.list -> RLS query.
     */
    @GetMapping(value = "/api/v1/workspaces/{workspaceId}/templates", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api138_get", summary = "List active Documentation Templates in Workspace and Tenant scope")
    @ApiResponse(responseCode = "200", description = "Paged template list", useReturnTypeSchema = true,
            headers = @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")))
    public ResponseEntity<SuccessResponse<TemplateListPage>> list(
            @PathVariable UUID workspaceId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @RequestParam(required = false) @Size(max = 100) String kind,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        requireKnownListParams(request);
        // [Reused: StaffReadAccessResolver.resolve] Fail-closed S01 API-038 access context lookup.
        var actor = authority.resolve(jwt, correlation(request));
        var result = service.list(workspaceId, page, size, kind, actor);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.TEMPLATES_LOADED, result));
    }

    /**
     * API-139: Creates an ACTIVE workspace template with immutable version 1 and audit.
     * Flow: JWT -> StaffReadAccessResolver.resolve -> TemplateServiceImpl.create -> TemplateEtags.format.
     */
    @PostMapping(value = "/api/v1/workspaces/{workspaceId}/templates",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api139_post", summary = "Create a Documentation Template in Workspace scope")
    @ApiResponse(responseCode = "201", description = "Template created", useReturnTypeSchema = true,
            headers = {
                    @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")),
                    @Header(name = "ETag", schema = @Schema(type = "string"))})
    @ApiResponse(responseCode = "409", description = "Duplicate active template name",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
    @ApiResponse(responseCode = "415", description = "Unsupported media type",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
    public ResponseEntity<SuccessResponse<TemplateView>> create(
            @PathVariable UUID workspaceId,
            @Valid @RequestBody TemplateCreateRequest body,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        String correlationId = correlation(request);
        var actor = authority.resolve(jwt, correlationId);
        var result = service.create(workspaceId, body, actor, correlationId);
        return ResponseEntity.status(HttpStatus.CREATED)
                .eTag(TemplateEtags.format(result.getTemplateId(), result.getVersionNo()))
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.TEMPLATE_CREATED, result));
    }

    /**
     * API-140: Reads template detail and latest version with strong ETag.
     * Flow: JWT -> StaffReadAccessResolver.resolve -> TemplateServiceImpl.detail -> TemplateEtags.format.
     */
    @GetMapping(value = "/api/v1/templates/{templateId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api140_get", summary = "Get Documentation Template detail and latest version")
    @ApiResponse(responseCode = "200", description = "Template detail", useReturnTypeSchema = true,
            headers = {
                    @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")),
                    @Header(name = "ETag", schema = @Schema(type = "string"))})
    @ApiResponse(responseCode = "404", description = "Template not found or outside tenant",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
    public ResponseEntity<SuccessResponse<TemplateView>> detail(
            @PathVariable UUID templateId,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        if (!request.getParameterMap().isEmpty()) {
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "No query parameters accepted.");
        }
        var actor = authority.resolve(jwt, correlation(request));
        var result = service.detail(templateId, actor);
        return ResponseEntity.ok()
                .eTag(TemplateEtags.format(result.getTemplateId(), result.getVersionNo()))
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.TEMPLATE_LOADED, result));
    }

    /**
     * API-141: Updates workspace template metadata and appends an immutable version under If-Match ETag.
     * Flow: TemplateEtags.require -> StaffReadAccessResolver.resolve -> TemplateServiceImpl.patch.
     */
    @PatchMapping(value = "/api/v1/templates/{templateId}",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api141_patch", summary = "Update Documentation Template, sections and format rules")
    @ApiResponse(responseCode = "200", description = "Template updated", useReturnTypeSchema = true,
            headers = {
                    @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")),
                    @Header(name = "ETag", schema = @Schema(type = "string"))})
    @ApiResponse(responseCode = "404", description = "Template not found or outside tenant",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
    @ApiResponse(responseCode = "409", description = "Template retired or duplicate name",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
    @ApiResponse(responseCode = "412", description = "ETag version conflict",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
    @ApiResponse(responseCode = "415", description = "Unsupported media type",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
    @ApiResponse(responseCode = "428", description = "If-Match header required",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
    public ResponseEntity<SuccessResponse<TemplateView>> patch(
            @PathVariable UUID templateId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody TemplatePatchRequest body,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        int expectedVersionNo = TemplateEtags.require(templateId, ifMatch);
        String correlationId = correlation(request);
        var actor = authority.resolve(jwt, correlationId);
        var result = service.patch(templateId, expectedVersionNo, body, actor, correlationId);
        return ResponseEntity.ok()
                .eTag(TemplateEtags.format(result.getTemplateId(), result.getVersionNo()))
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.TEMPLATE_UPDATED, result));
    }

    private static void requireKnownListParams(HttpServletRequest request) {
        for (var entry : request.getParameterMap().entrySet()) {
            String param = entry.getKey();
            String[] values = entry.getValue();
            if (!LIST_QUERY_PARAMS.contains(param) || values.length != 1
                    || (!"kind".equals(param) && values[0].isBlank())) {
                throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST,
                        "Unsupported or invalid query parameter: " + param);
            }
        }
    }

    private static String correlation(HttpServletRequest request) {
        return (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE);
    }
}
