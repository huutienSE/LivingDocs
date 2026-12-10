package com.livingdocs.document.controller;

import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.request.PublishRequest;
import com.livingdocs.document.dto.response.PublishedDocumentVersionView;
import com.livingdocs.document.dto.response.PublishProblem;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.exception.ApiProblems;
import com.livingdocs.document.exception.ReviewErrorCode;
import java.net.URI;
import com.livingdocs.document.service.DocumentPublishService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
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
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class DocumentPublishController {
    private final DocumentPublishService publish;

    private final ApiProblems problems;

    @Operation(operationId = "api127_post", tags = "S04 Public",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = PublishRequest.class))))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Committed Publish result or stored replay",
                    headers = {
                            @Header(name = "ETag", schema = @Schema(type = "string")),
                            @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")),
                            @Header(name = "X-Correlation-ID", schema = @Schema(type = "string"))
                    },
                    useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "Invalid request or ETag",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = PublishProblem.class))),
            @ApiResponse(responseCode = "401", description = "Unauthenticated",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = PublishProblem.class))),
            @ApiResponse(responseCode = "403", description = "Publish permission is required",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = PublishProblem.class))),
            @ApiResponse(responseCode = "404", description = "Version is not visible",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = PublishProblem.class))),
            @ApiResponse(responseCode = "406", description = "Unsupported response media type",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = PublishProblem.class))),
            @ApiResponse(responseCode = "409", description = "State, source or idempotency conflict",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = PublishProblem.class))),
            @ApiResponse(responseCode = "412", description = "Version revision conflict",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = PublishProblem.class))),
            @ApiResponse(responseCode = "415", description = "Unsupported request media type",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = PublishProblem.class))),
            @ApiResponse(responseCode = "422", description = "Insufficient persisted source evidence",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = PublishProblem.class))),
            @ApiResponse(responseCode = "428", description = "If-Match is required",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = PublishProblem.class))),
            @ApiResponse(responseCode = "500", description = "Persistence failure",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = PublishProblem.class))),
            @ApiResponse(responseCode = "503", description = "Authorization, source validation or write lock unavailable",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = PublishProblem.class)))
    })
    @PostMapping(path = "/api/v1/document-versions/{versionId}/publish", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SuccessResponse<PublishedDocumentVersionView>> publish(@PathVariable UUID versionId, @Valid @RequestBody PublishRequest body,
            @Parameter(required = true) @RequestHeader(value = "If-Match", required = false) String etag,
            @NotNull @Pattern(regexp = "^[A-Za-z0-9._:-]{1,128}$")
            @Parameter(required = true, schema = @Schema(pattern = "^[A-Za-z0-9._:-]{1,128}$"))
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt, HttpServletRequest servlet) {
        var outcome = publish.publish(versionId, VersionEtags.require(versionId, etag), key, jwt,
                (String) servlet.getAttribute(RequestCorrelationFilter.ATTRIBUTE));
        return switch (outcome) {
            case DocumentPublishService.Published published -> ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .eTag(VersionEtags.format(versionId, published.response().getData().getRevision()))
                    .body(published.response());
            case DocumentPublishService.RevalidationRequired conflict -> throw new RecordedSourceConflict(conflict);
        };
    }

    @ExceptionHandler(RecordedSourceConflict.class)
    public ResponseEntity<ProblemDetail> sourceChanged(RecordedSourceConflict error, HttpServletRequest request) {
        var result = error.outcome;
        var problem = problems.create(request, ReviewErrorCode.SOURCE_CHANGED_REVALIDATION_REQUIRED, result.detail());
        problem.setInstance(URI.create("urn:uuid:" + result.occurrenceId()));
        problem.setProperty("correlationId", result.correlationId());
        return ResponseEntity.status(HttpStatus.CONFLICT).cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON).body(problem);
    }

    private static final class RecordedSourceConflict extends RuntimeException {
        private final DocumentPublishService.RevalidationRequired outcome;
        private RecordedSourceConflict(DocumentPublishService.RevalidationRequired outcome) {
            this.outcome = outcome;
        }
    }
}
