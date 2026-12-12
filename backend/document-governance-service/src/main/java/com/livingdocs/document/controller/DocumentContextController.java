package com.livingdocs.document.controller;

import com.livingdocs.document.dto.request.DocumentContextRequest;
import com.livingdocs.document.dto.response.DocumentContextView;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.exception.InsufficientReviewScopeException;
import com.livingdocs.document.model.SuccessCode;
import com.livingdocs.document.service.DocumentContextService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class DocumentContextController {
    private final DocumentContextService context;

    @PostMapping(value = "/internal/v1/documents/context",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api162_post", summary = "Read authoritative Published document context for S05")
    public ResponseEntity<SuccessResponse<DocumentContextView>> context(
            @Valid @RequestBody DocumentContextRequest request, @AuthenticationPrincipal Jwt workload) {
        var scope = request.getScope();
        if (workload == null || !scope.getTenantId().toString().equals(workload.getClaimAsString("tenant_id"))
                || !scope.getWorkspaceId().toString().equals(workload.getClaimAsString("workspace_id"))
                || !scope.getRepositoryConnectionId().toString().equals(workload.getClaimAsString("repository_connection_id"))
                || !(workload.getClaims().get("binding_revision") instanceof Number binding) || binding.longValue() < 1
                || !(workload.getClaims().get("authz_revision") instanceof Number authz) || authz.longValue() < 0) {
            throw new InsufficientReviewScopeException();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.DOCUMENT_CONTEXT_LOADED, context.read(request)));
    }
}
