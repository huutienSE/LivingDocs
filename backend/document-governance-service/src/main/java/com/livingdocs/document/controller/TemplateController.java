package com.livingdocs.document.controller;

import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.request.TemplateCloneRequest;
import com.livingdocs.document.dto.response.ReviewProblem;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.dto.response.TemplateCloneResponse;
import com.livingdocs.document.model.SuccessCode;
import com.livingdocs.document.service.TemplateCloneService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(value = "/api/v1/templates", produces = MediaType.APPLICATION_JSON_VALUE)
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
public class TemplateController {
    private final TemplateCloneService templates;

    @PostMapping(value = "/{templateId}/clone", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api142_post", summary = "Clone a workspace template")
    @ApiResponse(responseCode = "201", description = "Template cloned with initial version and audit")
    @ApiResponse(responseCode = "400", description = "Invalid request",
            content = @Content(mediaType = "application/problem+json",
                    schema = @Schema(implementation = ReviewProblem.class)))
    @ApiResponse(responseCode = "401", description = "Unauthenticated",
            content = @Content(mediaType = "application/problem+json",
                    schema = @Schema(implementation = ReviewProblem.class)))
    @ApiResponse(responseCode = "403", description = "Clone action not authorized",
            content = @Content(mediaType = "application/problem+json",
                    schema = @Schema(implementation = ReviewProblem.class)))
    @ApiResponse(responseCode = "404", description = "Template not found",
            content = @Content(mediaType = "application/problem+json",
                    schema = @Schema(implementation = ReviewProblem.class)))
    public ResponseEntity<SuccessResponse<TemplateCloneResponse>> clone(
            @PathVariable UUID templateId,
            @Valid @RequestBody TemplateCloneRequest body,
            @AuthenticationPrincipal Jwt actor,
            HttpServletRequest request) {
        String correlationId = (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE);
        var result = templates.clone(templateId, body, actor, correlationId);
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.TEMPLATE_CLONED, result));
    }
}
