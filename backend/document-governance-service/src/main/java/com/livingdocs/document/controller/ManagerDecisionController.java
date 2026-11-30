package com.livingdocs.document.controller;

import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.request.ManagerDecisionRequest;
import com.livingdocs.document.dto.response.ReviewProblem;
import com.livingdocs.document.dto.response.ReviewResponse;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.client.S01ApprovalAuthorizationClient;
import com.livingdocs.document.model.ManagerDecisionCommand;
import com.livingdocs.document.service.DocumentApprovalService;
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
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

/** API-124: Manager final approval, return, or reject of a version at MANAGER_APPROVAL. */
@RestController
@RequestMapping("/api/v1/document-versions")
@RequiredArgsConstructor
public class ManagerDecisionController {
    private final DocumentApprovalService service;
    private final S01ApprovalAuthorizationClient actors;

    @PostMapping(value = "/{versionId}/manager-decisions", produces = "application/json")
    @Operation(operationId = "recordManagerDecision",
            summary = "Final approve, return to Staff or Developer, or reject a version awaiting Manager approval",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ManagerDecisionRequest.class))))
    @Parameter(name = "X-Correlation-ID", in = ParameterIn.HEADER, required = false,
            description = "1-64 ASCII letters, digits, dots, underscores or hyphens; otherwise a UUID is generated.",
            schema = @Schema(type = "string"))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Persisted version state; original response for exact replay.",
                    headers = {@Header(name = "ETag", schema = @Schema(type = "string")),
                            @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store"))},
                    useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "Invalid request or Idempotency-Key", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "401", description = "Unauthenticated", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN_SCOPE, SELF_APPROVAL_FORBIDDEN or PERMISSION_REVOKED", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "404", description = "Version not found or out of scope", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "409", description = "STATE_TRANSITION_FORBIDDEN, IDEMPOTENCY_CONFLICT, SOURCE_CHANGED_REVALIDATION_REQUIRED or NO_ELIGIBLE_APPROVER", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "412", description = "REVISION_CONFLICT: If-Match is stale", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "422", description = "RETURN_REASON_REQUIRED or SOURCE_EVIDENCE_INSUFFICIENT", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "428", description = "If-Match required", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "500", description = "Persistence failure; nothing committed", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "503", description = "S01 authorization or S02 source validation unavailable (fail-closed)", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
    })
    public ResponseEntity<SuccessResponse<ReviewResponse>> decide(@PathVariable UUID versionId,
            @Valid @RequestBody ManagerDecisionRequest body,
            @Parameter(required = true, description = "Exact strong version ETag; missing returns 428.")
            @RequestHeader(value = "If-Match", required = false) String etag,
            @Parameter(required = true, schema = @Schema(pattern = "^[A-Za-z0-9._:-]{1,128}$"))
            @NotNull @Pattern(regexp = "^[A-Za-z0-9._:-]{1,128}$")
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        var actor = actors.resolveManager(jwt);
        var command = new ManagerDecisionCommand(body.decision(), body.reason(), body.sourceEvidenceRef());
        var result = service.decide(versionId, command, VersionEtags.require(versionId, etag), key, actor,
                jwt.getTokenValue(), (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE));
        return ResponseEntity.ok()
                .eTag(VersionEtags.format(result.getData().getVersionId(), result.getData().getRevision()))
                .cacheControl(CacheControl.noStore()).body(result);
    }
}
