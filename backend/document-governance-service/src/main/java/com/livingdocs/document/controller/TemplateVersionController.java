package com.livingdocs.document.controller;

import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.request.DocumentVersionsQuery;
import com.livingdocs.document.dto.response.*;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.model.SuccessCode;
import com.livingdocs.document.security.StaffReadAccessResolver;
import com.livingdocs.document.service.TemplateVersionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class TemplateVersionController {
    private final TemplateVersionService service;
    private final StaffReadAccessResolver authority;

    @GetMapping(value = "/api/v1/templates/{templateId}/versions",
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api144_get", summary = "Template version history, newest first")
    @ApiResponse(responseCode = "200", description = "Paged template version history", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "401", description = "Authentication required")
    @ApiResponse(responseCode = "403", description = "Template read permission required",
            content = @Content(mediaType = "application/problem+json",
                    schema = @Schema(implementation = DocumentReadProblem.class)))
    @ApiResponse(responseCode = "404", description = "Template absent or outside scope",
            content = @Content(mediaType = "application/problem+json",
                    schema = @Schema(implementation = DocumentReadProblem.class)))
    public ResponseEntity<SuccessResponse<TemplateVersionPage>> versions(
            @PathVariable UUID templateId,
            @Valid @ParameterObject @ModelAttribute DocumentVersionsQuery query,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        requirePageParameters(request);
        var actor = authority.resolve(jwt,
                (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE));
        var view = service.versions(templateId, actor, query);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.TEMPLATE_VERSIONS_LOADED, view));
    }

    private static void requirePageParameters(HttpServletRequest request) {
        if (request.getParameterMap().entrySet().stream().anyMatch(e ->
                !Set.of("page", "size").contains(e.getKey())
                        || e.getValue().length != 1 || e.getValue()[0].isBlank()))
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST,
                    "Only single page/size parameters are accepted.");
    }
}