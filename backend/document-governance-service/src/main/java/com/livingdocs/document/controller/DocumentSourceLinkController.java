package com.livingdocs.document.controller;

import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.request.DocumentSourceLinksRequest;
import com.livingdocs.document.dto.request.SourceLinkLookupRequest;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.exception.InsufficientReviewScopeException;
import com.livingdocs.document.model.SuccessCode;
import com.livingdocs.document.repository.DocumentSourceLinkRepository.Link;
import com.livingdocs.document.service.DocumentSourceLinkService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;

@RestController @RequiredArgsConstructor
public class DocumentSourceLinkController {
    private final DocumentSourceLinkService service;

    @GetMapping(value = "/api/v1/documents/{documentId}/source-links", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api103_get", summary = "Read document source links")
    public ResponseEntity<SuccessResponse<List<Link>>> list(@PathVariable UUID documentId,
            @AuthenticationPrincipal Jwt actor, HttpServletRequest http) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(
                SuccessCode.DOCUMENT_SOURCE_LINKS_LOADED,
                service.list(documentId, actor, (String) http.getAttribute(RequestCorrelationFilter.ATTRIBUTE))));
    }

    @PutMapping(value = "/api/v1/documents/{documentId}/source-links",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api170_put", summary = "Replace explicit source links for an exact Draft version",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = DocumentSourceLinksRequest.class),
                            examples = @ExampleObject(value = """
                                    {"documentVersionId":"55555555-5555-4555-8555-555555555555","completeness":"COMPLETE","links":[{"documentVersionId":"55555555-5555-4555-8555-555555555555","sourcePath":"src/main/java/com/example/OrderService.java","symbol":"OrderService"}]}
                                    """))))
    public ResponseEntity<SuccessResponse<List<Link>>> replace(@PathVariable UUID documentId,
            @Valid @RequestBody DocumentSourceLinksRequest body, @AuthenticationPrincipal Jwt actor,
            HttpServletRequest http) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(
                SuccessCode.DOCUMENT_SOURCE_LINKS_UPDATED,
                service.replace(documentId, body, actor,
                        (String) http.getAttribute(RequestCorrelationFilter.ATTRIBUTE))));
    }

    // S03 cần tìm những tài liệu liên quan đến mã nguồn vừa thay đổi.
    @PostMapping(value = "/internal/v1/documents/source-links/lookup",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api171_post", summary = "Reverse lookup exact source links for S03",
            description = "Batch mapping coverage only. Enumerates every current Published and active workflow version; missing assessments are PARTIAL. S03 must exhaust hasMore, compare mappingFingerprint across all batches/pages and recheck the source generation before concluding impact. Unverified sections return document-level matches.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = SourceLinkLookupRequest.class),
                            examples = @ExampleObject(value = """
                                    {"tenantId":"11111111-1111-4111-8111-111111111111","workspaceId":"22222222-2222-4222-8222-222222222222","repositoryConnectionId":"33333333-3333-4333-8333-333333333333","changedPaths":["src/main/java/com/example/OrderService.java"],"symbol":"OrderService","page":0,"size":50}
                                    """))))
    public ResponseEntity<SuccessResponse<DocumentSourceLinkService.LookupResult>> lookup(
            @Valid @RequestBody SourceLinkLookupRequest body, @AuthenticationPrincipal Jwt workload) {
        if (workload == null || !body.getTenantId().toString().equals(workload.getClaimAsString("tenant_id"))
                || !body.getWorkspaceId().toString().equals(workload.getClaimAsString("workspace_id"))
                || !body.getRepositoryConnectionId().toString().equals(
                        workload.getClaimAsString("repository_connection_id"))) {
            throw new InsufficientReviewScopeException();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(
                SuccessCode.DOCUMENT_SOURCE_LINKS_MATCHED, service.lookup(body)));
    }
}
