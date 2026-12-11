package com.livingdocs.document.controller;

import com.livingdocs.document.client.S01ApprovalAuthorizationClient;
import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.request.ManagerDecisionRequest;
import com.livingdocs.document.dto.response.ReviewProblem;
import com.livingdocs.document.dto.response.ReviewResponse;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.mapper.ManagerDecisionMapper;
import com.livingdocs.document.model.ManagerDecisionResult;
import com.livingdocs.document.service.DocumentApprovalDecisionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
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

@RestController
@RequestMapping("/api/v1/document-versions")
@RequiredArgsConstructor
public class ManagerDecisionController {
    private final DocumentApprovalDecisionService service;
    private final S01ApprovalAuthorizationClient authority;
    private final ManagerDecisionMapper mapper;

    @PostMapping(value = "/{versionId}/manager-decisions",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api124_post",
            summary = "Record Manager final approval, return, or reject decision",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ManagerDecisionRequest.class))))
    @Parameter(name = "X-Correlation-ID", in = ParameterIn.HEADER, required = false,
            description = "1-64 ASCII letters, digits, dots, underscores or hyphens, starting with a letter or digit; otherwise a UUID is generated.",
            schema = @Schema(type = "string"))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Persisted manager decision state or original replay response",
                    headers = {
                            @Header(name = "ETag", schema = @Schema(type = "string")),
                            @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")),
                            @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store"))
                    },
                    useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "Invalid request or malformed ETag", headers = @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "401", description = "Unauthenticated", headers = {@Header(name = "WWW-Authenticate", schema = @Schema(type = "string", allowableValues = "Bearer")), @Header(name = "X-Correlation-ID", schema = @Schema(type = "string"))}, content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "403", description = "Forbidden or self-approval blocked", headers = @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "404", description = "Version not found", headers = @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "405", description = "Method not allowed", headers = {@Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), @Header(name = "Allow", schema = @Schema(type = "string"))}, content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "406", description = "Response media type not acceptable", headers = @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "409", description = "State, source, concurrency or idempotency conflict", headers = @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "412", description = "Revision conflict", headers = @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "415", description = "Unsupported request media type", headers = @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "422", description = "Missing return/reject reason or invalid evidence", headers = @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "428", description = "If-Match required", headers = @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "500", description = "Persistence failure", headers = @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "503", description = "S01 authorization or S02 source validation unavailable", headers = @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
    })
    public ResponseEntity<SuccessResponse<ReviewResponse>> decide(
            @PathVariable UUID versionId,
            @Valid @RequestBody ManagerDecisionRequest body,
            @Parameter(required = true, description = "Strong version ETag or complete API-123 context ETag; checks embedded revision. Missing returns 428.")
            @RequestHeader(value = "If-Match", required = false) String etag,
            @Parameter(required = true, schema = @Schema(pattern = "^[A-Za-z0-9._:-]{1,128}$"))
            @NotNull @Pattern(regexp = "^[A-Za-z0-9._:-]{1,128}$")
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        long expectedRevision = VersionEtags.require(versionId, etag);
        var actor = authority.resolve(jwt);
        var result = service.decide(versionId, mapper.toCommand(body), expectedRevision, key, actor,
                jwt.getTokenValue(), (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE));
        return response(result);
    }

    private ResponseEntity<SuccessResponse<ReviewResponse>> response(ManagerDecisionResult result) {
        var envelope = SuccessResponse.of(result.receipt().outcomeCode(), result.receipt().description(),
                mapper.toResponse(result));
        return ResponseEntity.ok()
                .eTag(VersionEtags.format(envelope.getData().getVersionId(), envelope.getData().getRevision()))
                .cacheControl(CacheControl.noStore())
                .body(envelope);
    }
}
