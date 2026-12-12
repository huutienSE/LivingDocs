package com.livingdocs.document.controller;

import com.livingdocs.document.dto.request.DocumentCandidateRequest;
import com.livingdocs.document.dto.response.DocumentCandidateResponse;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.dto.response.ReviewProblem;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.DocumentCandidateException;
import com.livingdocs.document.model.DocumentCandidateOperation.Scope;
import com.livingdocs.document.model.SuccessCode;
import com.livingdocs.document.service.DocumentCandidateService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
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
@RequiredArgsConstructor
@SecurityRequirement(name = "serviceAuth")
@ApiResponse(responseCode = "200", description = "Candidate operation receipt", useReturnTypeSchema = true,
        headers = @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")))
@ApiResponse(responseCode = "400", description = "Invalid request",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ReviewProblem.class)))
@ApiResponse(responseCode = "401", description = "Service token required",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ReviewProblem.class)))
@ApiResponse(responseCode = "403", description = "Scoped operation denied",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ReviewProblem.class)))
@ApiResponse(responseCode = "404", description = "Candidate resource is not visible",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ReviewProblem.class)))
@ApiResponse(responseCode = "503", description = "Scoped authority unavailable",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ReviewProblem.class)))
@RequestMapping("/internal/v1/document-candidates")
public class DocumentCandidateController {
    private static final String PATH = "/internal/v1/document-candidates";
    private final DocumentCandidateService candidates;

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api160_post", summary = "Materialize an eligible official AI proposal")
    @ApiResponse(responseCode = "409", description = "Source, base, operation or existing Draft conflict",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ReviewProblem.class)))
    @ApiResponse(responseCode = "422", description = "Grounded evidence insufficient",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ReviewProblem.class)))
    public ResponseEntity<SuccessResponse<DocumentCandidateResponse>> materialize(
            @Valid @RequestBody DocumentCandidateRequest body, @RequestHeader("Idempotency-Key") String key,
            @AuthenticationPrincipal Jwt token, HttpServletRequest request) {
        Scope scope = scope(token, request, PATH);
        if (!scope.equals(new Scope(body.tenantId(), body.workspaceId(), body.repositoryConnectionId()))) throw denied();
        var data = candidates.materialize(scope, body, key, correlation(request));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(SuccessCode.CANDIDATE_MATERIALIZED, data));
    }

    @GetMapping(value = "/{operationId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api161_get", summary = "Read a scoped candidate materialization receipt")
    public ResponseEntity<SuccessResponse<DocumentCandidateResponse>> lookup(@PathVariable UUID operationId,
            @AuthenticationPrincipal Jwt token, HttpServletRequest request) {
        var data = candidates.lookup(scope(token, request, PATH + "/" + operationId), operationId, correlation(request));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(SuccessCode.CANDIDATE_LOADED, data));
    }

    private static Scope scope(Jwt token, HttpServletRequest request, String path) {
        if (token == null || !path.equals(token.getClaimAsString("http_path"))
                || !path.equals(request.getRequestURI()) || request.getQueryString() != null) throw denied();
        try {
            return new Scope(uuid(token, "tenant_id"), uuid(token, "workspace_id"),
                    uuid(token, "repository_connection_id"));
        } catch (IllegalArgumentException invalid) {
            throw denied();
        }
    }

    private static UUID uuid(Jwt token, String name) {
        String raw = token.getClaimAsString(name);
        if (raw == null) throw new IllegalArgumentException("Missing scope");
        UUID id = UUID.fromString(raw);
        if (!id.toString().equals(raw) || id.equals(new UUID(0, 0))) throw new IllegalArgumentException("Invalid scope");
        return id;
    }

    private static DocumentCandidateException denied() {
        return new DocumentCandidateException(ReviewErrorCode.REVIEW_FORBIDDEN, "Candidate scope is not permitted.");
    }

    private static String correlation(HttpServletRequest request) {
        return (String) request.getAttribute(com.livingdocs.document.config.RequestCorrelationFilter.ATTRIBUTE);
    }
}
