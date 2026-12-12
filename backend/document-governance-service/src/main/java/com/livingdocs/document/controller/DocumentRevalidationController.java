package com.livingdocs.document.controller;

import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.response.RevalidationResultView;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.service.DocumentRevalidationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class DocumentRevalidationController {
    private final DocumentRevalidationService service;

    @Operation(operationId = "api114_post", tags = "S04 Public")
    @PostMapping(path = "/api/v1/document-versions/{versionId}/revalidations", produces = "application/json")
    public ResponseEntity<SuccessResponse<RevalidationResultView>> revalidate(@PathVariable UUID versionId,
            @Parameter(required = true) @RequestHeader(value = "If-Match", required = false) String etag,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        var result = service.revalidate(versionId, VersionEtags.require(versionId, etag), jwt,
                (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .eTag(VersionEtags.format(versionId, result.getData().getRevision())).body(result);
    }
}
