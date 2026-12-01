package com.livingdocs.identity.controller;

import com.livingdocs.identity.dto.request.AddWorkspaceMemberRequest;
import com.livingdocs.identity.dto.request.ReplaceWorkspaceRolesRequest;
import com.livingdocs.identity.dto.response.SuccessResponse;
import com.livingdocs.identity.dto.response.WorkspaceMembershipResponse;
import com.livingdocs.identity.model.SuccessCode;
import com.livingdocs.identity.service.WorkspaceMembershipAdministrationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class WorkspaceMembershipController {
    private final WorkspaceMembershipAdministrationService service;

    @GetMapping("/api/v1/tenants/{tenantId}/workspaces/{workspaceId}/memberships")
    @Operation(operationId = "api033_get", security = @SecurityRequirement(name = "bearerAuth"))
    public ResponseEntity<SuccessResponse<List<WorkspaceMembershipResponse>>> list(
            @AuthenticationPrincipal Jwt user, @PathVariable UUID tenantId, @PathVariable UUID workspaceId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.WORKSPACE_MEMBERS_LOADED,
                        service.list(actor(user), tenantId, workspaceId)));
    }

    @PostMapping("/api/v1/tenants/{tenantId}/workspaces/{workspaceId}/memberships")
    @Operation(operationId = "api034_post", security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "201", description = "Workspace member added")
    public ResponseEntity<SuccessResponse<WorkspaceMembershipResponse>> add(
            @AuthenticationPrincipal Jwt user, @PathVariable UUID tenantId, @PathVariable UUID workspaceId,
            @Valid @RequestBody AddWorkspaceMemberRequest body) {
        var added = service.add(actor(user), tenantId, workspaceId, body.getTenantMembershipId());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.WORKSPACE_MEMBER_ADDED, added));
    }

    @DeleteMapping("/api/v1/tenants/{tenantId}/workspaces/{workspaceId}/memberships/{membershipId}")
    @Operation(operationId = "api035_delete", security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "204", description = "Workspace member revoked")
    public ResponseEntity<Void> revoke(@AuthenticationPrincipal Jwt user,
            @PathVariable UUID tenantId, @PathVariable UUID workspaceId, @PathVariable UUID membershipId) {
        service.revoke(actor(user), tenantId, workspaceId, membershipId);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PutMapping("/api/v1/tenants/{tenantId}/workspaces/{workspaceId}/memberships/{membershipId}/roles")
    @Operation(operationId = "api036_put", security = @SecurityRequirement(name = "bearerAuth"))
    public ResponseEntity<SuccessResponse<WorkspaceMembershipResponse>> replaceRoles(
            @AuthenticationPrincipal Jwt user, @PathVariable UUID tenantId, @PathVariable UUID workspaceId,
            @PathVariable UUID membershipId, @RequestHeader("If-Match") String ifMatch,
            @Valid @RequestBody ReplaceWorkspaceRolesRequest body) {
        if (!ifMatch.matches("\"[0-9]+\"")) {
            throw new IllegalArgumentException("If-Match must contain a quoted role set version");
        }
        long expected = Long.parseLong(ifMatch.substring(1, ifMatch.length() - 1));
        var changed = service.replaceRoles(actor(user), tenantId, workspaceId, membershipId,
                expected, body.getRoleCodes());
        return ResponseEntity.ok().eTag("\"" + changed.getRoleSetVersion() + "\"")
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.WORKSPACE_ROLES_REPLACED, changed));
    }

    @GetMapping("/api/v1/tenants/{tenantId}/workspaces/{workspaceId}/roles")
    @Operation(operationId = "api037_get", security = @SecurityRequirement(name = "bearerAuth"))
    public ResponseEntity<SuccessResponse<List<String>>> roleCatalog(
            @AuthenticationPrincipal Jwt user, @PathVariable UUID tenantId, @PathVariable UUID workspaceId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.WORKSPACE_ROLE_CATALOG_LOADED,
                        service.roleCatalog(actor(user), tenantId, workspaceId)));
    }

    private UUID actor(Jwt user) {
        return UUID.fromString(user.getSubject());
    }
}
