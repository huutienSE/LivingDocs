package com.livingdocs.document.controller;

import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.request.PublishRequest;
import com.livingdocs.document.service.DocumentPublishService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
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

    @Operation(operationId = "api127_post", tags = "S04 Public")
    @PostMapping(path = "/api/v1/document-versions/{versionId}/publish", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> publish(@PathVariable UUID versionId, @Valid @RequestBody PublishRequest body,
            @Parameter(required = true) @RequestHeader(value = "If-Match", required = false) String etag,
            @NotNull @Pattern(regexp = "^[A-Za-z0-9._:-]{1,128}$")
            @Parameter(required = true) @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt, HttpServletRequest servlet) {
        var outcome = publish.publish(versionId, VersionEtags.require(versionId, etag), key, jwt,
                (String) servlet.getAttribute(RequestCorrelationFilter.ATTRIBUTE));
        var response = ResponseEntity.status(outcome.status()).cacheControl(CacheControl.noStore());
        if (outcome.revision() != null) {
            response.eTag(VersionEtags.format(versionId, outcome.revision()));
        }
        return response.contentType(outcome.status() == 200 ? MediaType.APPLICATION_JSON : MediaType.APPLICATION_PROBLEM_JSON)
                .body(outcome.body());
    }
}
