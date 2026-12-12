package com.livingdocs.document.controller;

import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.request.ReviewCommentsQuery;
import com.livingdocs.document.dto.response.*;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.model.SuccessCode;
import com.livingdocs.document.security.StaffReadAccessResolver;
import com.livingdocs.document.service.ReviewCommentsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.*;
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
@RequestMapping("/api/v1/document-versions")
@RequiredArgsConstructor
public class ReviewCommentsController {
    private static final Set<String> PARAMETERS = Set.of("page", "size");
    private final ReviewCommentsService service;
    // This resolver is the shared API-038 transport; role restrictions belong to endpoint policies.
    private final StaffReadAccessResolver authority;

    @GetMapping(value = "/{versionId}/review-comments", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api117_get", summary = "Persisted review comments within document scope")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Chronological scoped comments; sectionRef is historical, not a validated current anchor", useReturnTypeSchema = true,
                headers = {@Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")),
                    @Header(name = "X-Correlation-ID", schema = @Schema(type = "string"))}),
        @ApiResponse(responseCode = "400", description = "Invalid version ID or paging query", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
        @ApiResponse(responseCode = "401", description = "JWT missing or invalid", headers = @Header(name = "WWW-Authenticate", schema = @Schema(type = "string", allowableValues = "Bearer")), content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
        @ApiResponse(responseCode = "403", description = "Document read permission missing", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
        @ApiResponse(responseCode = "404", description = "Version absent or outside document scope", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
        @ApiResponse(responseCode = "405", description = "Unsupported method", headers = @Header(name = "Allow", schema = @Schema(type = "string")), content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
        @ApiResponse(responseCode = "406", description = "Unsupported response media type", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
        @ApiResponse(responseCode = "500", description = "Comment persistence failure or query timeout", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
        @ApiResponse(responseCode = "503", description = "S01 authority unavailable or malformed", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
    })
    public ResponseEntity<SuccessResponse<ReviewCommentList>> list(@PathVariable UUID versionId,
            @Valid @ParameterObject @ModelAttribute ReviewCommentsQuery query,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        if (request.getParameterMap().entrySet().stream().anyMatch(e -> !PARAMETERS.contains(e.getKey())
                || e.getValue().length != 1 || e.getValue()[0].isBlank()))
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "Only single page/size parameters are accepted.");
        var result = service.list(versionId, authority.resolve(jwt,
                (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE)), query);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(SuccessCode.REVIEW_COMMENTS_LOADED, result));
    }
}
