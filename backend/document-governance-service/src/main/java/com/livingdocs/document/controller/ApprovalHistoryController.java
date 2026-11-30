package com.livingdocs.document.controller;

import com.livingdocs.document.client.S01ApprovalAuthorizationClient;
import com.livingdocs.document.dto.response.ApprovalHistoryView;
import com.livingdocs.document.dto.response.ReviewProblem;
import com.livingdocs.document.service.DocumentApprovalService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.headers.Header;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

/** API-125: Manager decision history. Read path: no fresh S01 evaluation, so S01 outages do not block it. */
@RestController
@RequestMapping("/api/v1/document-versions")
@RequiredArgsConstructor
public class ApprovalHistoryController {
    private final DocumentApprovalService service;
    private final S01ApprovalAuthorizationClient actors;

    @GetMapping(value = "/{versionId}/approval-history", produces = "application/json")
    @Operation(operationId = "listApprovalHistory", summary = "Page of Manager decisions for a version, newest first")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "One page of decisions with a strong ETag.",
                    headers = {@Header(name = "ETag", schema = @Schema(type = "string")),
                            @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store"))},
                    useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "Invalid page or size", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "401", description = "Unauthenticated", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "404", description = "Version not found or out of scope", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
    })
    public ResponseEntity<ApprovalHistoryView> history(@PathVariable UUID versionId,
            @Parameter(description = "Zero-based page index.") @RequestParam(defaultValue = "0") @Min(0) int page,
            @Parameter(description = "Page size, 1 to 100.") @RequestParam(defaultValue = "20") int size,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        var actor = actors.resolveDocumentScope(jwt);
        var view = service.history(versionId, page, size, actor);
        return ResponseEntity.ok()
                .eTag("\"" + versionId + ":history-revision-" + view.revision() + "-page-" + page + "-size-" + size + "\"")
                .cacheControl(CacheControl.noStore()).body(view);
    }
}
