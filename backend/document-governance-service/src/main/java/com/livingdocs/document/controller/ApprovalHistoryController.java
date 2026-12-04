package com.livingdocs.document.controller;

import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.request.ApprovalHistoryQuery;
import com.livingdocs.document.dto.response.ApprovalHistoryView;
import com.livingdocs.document.dto.response.ReviewProblem;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewRequestException;
import com.livingdocs.document.model.SuccessCode;
import com.livingdocs.document.security.StaffReadAccessResolver;
import com.livingdocs.document.service.ApprovalHistoryService;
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
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/document-versions")
@RequiredArgsConstructor
public class ApprovalHistoryController {
    private static final Set<String> PARAMETERS = Set.of("page", "size");

    private final ApprovalHistoryService service;
    private final StaffReadAccessResolver authority;

    @GetMapping(value = "/{versionId}/approval-history", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api125_get", summary = "Approval history and current workflow status within document scope")
    @Parameter(name = "X-Correlation-ID", in = ParameterIn.HEADER, required = false,
            description = "1-64 ASCII letters, digits, dots, underscores or hyphens, starting with a letter or digit; otherwise a UUID is generated.",
            schema = @Schema(type = "string"))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Chronological scoped manager approval history and current version status",
                    headers = {
                            @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")),
                            @Header(name = "X-Correlation-ID", schema = @Schema(type = "string"))
                    },
                    useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "Invalid version ID or paging query", headers = @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "401", description = "JWT missing or invalid", headers = {@Header(name = "WWW-Authenticate", schema = @Schema(type = "string", allowableValues = "Bearer")), @Header(name = "X-Correlation-ID", schema = @Schema(type = "string"))}, content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "403", description = "Document read permission missing", headers = @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "404", description = "Version absent or outside document scope", headers = @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "405", description = "Only GET supported", headers = {@Header(name = "Allow", schema = @Schema(type = "string")), @Header(name = "X-Correlation-ID", schema = @Schema(type = "string"))}, content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "406", description = "Unsupported response media type", headers = @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "500", description = "History persistence failure or query timeout", headers = @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class))),
            @ApiResponse(responseCode = "503", description = "S01 authority unavailable or malformed", headers = @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")), content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ReviewProblem.class)))
    })
    public ResponseEntity<SuccessResponse<ApprovalHistoryView>> list(
            @PathVariable UUID versionId,
            @Valid @ParameterObject @ModelAttribute ApprovalHistoryQuery query,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        if (request.getParameterMap().entrySet().stream().anyMatch(e -> !PARAMETERS.contains(e.getKey())
                || e.getValue().length != 1 || e.getValue()[0].isBlank())) {
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST,
                    "Only single page/size parameters are accepted.");
        }
        var actor = authority.resolve(jwt, (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE));
        var result = service.list(versionId, actor, query);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.APPROVAL_HISTORY_LOADED, result));
    }
}
