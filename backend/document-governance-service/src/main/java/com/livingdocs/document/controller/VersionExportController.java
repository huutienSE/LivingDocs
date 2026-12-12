package com.livingdocs.document.controller;

import com.livingdocs.document.client.S01ApprovalAuthorizationClient;
import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.request.VersionExportRequest;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.dto.response.VersionExportPage;
import com.livingdocs.document.dto.response.VersionExportView;
import com.livingdocs.document.model.SuccessCode;
import com.livingdocs.document.service.VersionExportService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

/** API-128 controlled Git export request (202 queued) and API-129 export history. */
@RestController
@RequestMapping(value = "/api/v1/document-versions/{versionId}/exports",
        produces = MediaType.APPLICATION_JSON_VALUE)
@RequiredArgsConstructor
public class VersionExportController {
    private final VersionExportService exports;
    private final S01ApprovalAuthorizationClient authority;

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api128_post", tags = "S04 Public", summary = "Request a controlled Git export")
    public ResponseEntity<SuccessResponse<VersionExportView>> requestExport(@PathVariable UUID versionId,
                                                                            @Valid @RequestBody VersionExportRequest body,
                                                                            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                                                            @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        var actor = authority.resolve(jwt);
        var view = exports.requestExport(versionId, body, idempotencyKey, actor, String.valueOf(jwt.getAudience()),
                correlation(request));
        return ResponseEntity.status(HttpStatus.ACCEPTED).cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.EXPORT_QUEUED, view));
    }

    @GetMapping
    @Operation(operationId = "api129_get", tags = "S04 Public", summary = "List Git export history for a version")
    public ResponseEntity<SuccessResponse<VersionExportPage>> history(@PathVariable UUID versionId,
                                                                      @RequestParam(defaultValue = "0") @Min(0) int page,
                                                                      @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
                                                                      @AuthenticationPrincipal Jwt jwt) {
        var actor = authority.resolve(jwt);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.EXPORTS_LOADED, exports.history(versionId, page, size, actor)));
    }

    private static String correlation(HttpServletRequest request) {
        return (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE);
    }
}
