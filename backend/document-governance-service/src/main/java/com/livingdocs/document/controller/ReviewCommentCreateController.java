package com.livingdocs.document.controller;

import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.request.ReviewCommentCreate;
import com.livingdocs.document.dto.response.*;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.model.SuccessCode;
import com.livingdocs.document.security.StaffReadAccessResolver;
import com.livingdocs.document.service.ReviewCommentCreateService;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api/v1/document-versions") @RequiredArgsConstructor
public class ReviewCommentCreateController {
    private final ReviewCommentCreateService service;
    // Shared API-038 transport. This endpoint applies its own STAFF_SCOPE policy before writing.
    private final StaffReadAccessResolver authority;

    @PostMapping(value="/{versionId}/review-comments", consumes=MediaType.APPLICATION_JSON_VALUE, produces=MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId="api118_post", summary="Add feedback during Staff Review without changing workflow",
            description="Staff with DOCUMENT_STAFF_REVIEW in the exact workspace/repository scope. Actor/time are server-derived. sectionRef is opaque and optional; no remapping or section-existence certification. Feedback does not trigger Return for Revision. No automatic retry/idempotency guarantee.",
            requestBody=@io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,
                    content=@Content(mediaType="application/json",schema=@Schema(implementation=ReviewCommentCreate.class))))
    @ApiResponses({
        @ApiResponse(responseCode="201", description="Comment and audit stored atomically; workflow unchanged", useReturnTypeSchema=true,
                headers={@Header(name="Cache-Control",schema=@Schema(type="string",allowableValues="no-store")),@Header(name="X-Correlation-ID",schema=@Schema(type="string"))}),
        @ApiResponse(responseCode="400", description="Invalid JSON, fields, section reference, version ID or query", content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="401", description="JWT missing/invalid or S01 authentication denied", headers=@Header(name="WWW-Authenticate",schema=@Schema(type="string",allowableValues="Bearer")),content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="403", description="Staff review permission missing",content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="404", description="Version absent or outside tenant/workspace/repository scope",content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="405", description="Unsupported method",headers=@Header(name="Allow",schema=@Schema(type="string")),content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="406", description="Unsupported response media type",content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="409", description="Version is not in IN_REVIEW / STAFF_REVIEW",content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="415", description="JSON required",content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="500", description="Persistence/lock/query timeout; no changes committed",content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="503", description="S01 authority unavailable or malformed",content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class)))
    })
    public ResponseEntity<SuccessResponse<ReviewCommentView>> create(@PathVariable UUID versionId,
            @Valid @RequestBody ReviewCommentCreate body, @Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        if (!request.getParameterMap().isEmpty())
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "Query parameters are not accepted.");
        String correlation = (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE);
        var actor = authority.resolve(jwt, correlation); // HTTP occurs before the DB write transaction.
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.REVIEW_COMMENT_CREATED, service.create(versionId, body, actor, correlation)));
    }
}
