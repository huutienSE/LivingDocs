package com.livingdocs.identity.controller;

import com.livingdocs.identity.dto.request.CreateWorkspaceRequest;
import com.livingdocs.identity.dto.response.SuccessResponse;
import com.livingdocs.identity.dto.response.WorkspacePageResponse;
import com.livingdocs.identity.dto.response.WorkspaceResponse;
import com.livingdocs.identity.model.SuccessCode;
import com.livingdocs.identity.service.WorkspaceAdministrationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class WorkspaceController {
    private final WorkspaceAdministrationService service;

    @GetMapping("/api/v1/tenants/{tenantId}/workspaces")
    @Operation(operationId = "api028_get", security = @SecurityRequirement(name = "bearerAuth"))
    public ResponseEntity<SuccessResponse<WorkspacePageResponse>> list(
            @AuthenticationPrincipal Jwt user, @PathVariable UUID tenantId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.WORKSPACES_LOADED,
                        service.list(UUID.fromString(user.getSubject()), tenantId, page, size)));
    }

    @PostMapping("/api/v1/tenants/{tenantId}/workspaces")
    @Operation(operationId = "api029_post", security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Workspace created"),
            @ApiResponse(responseCode = "200", description = "Idempotent replay")
    })
    public ResponseEntity<SuccessResponse<WorkspaceResponse>> create(
            @AuthenticationPrincipal Jwt user, @PathVariable UUID tenantId,
            @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody CreateWorkspaceRequest body) {
        var created = service.create(UUID.fromString(user.getSubject()), tenantId, key, body.getName());
        return ResponseEntity.status(created.firstApplication() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.WORKSPACE_CREATED, created.workspace()));
    }
}
