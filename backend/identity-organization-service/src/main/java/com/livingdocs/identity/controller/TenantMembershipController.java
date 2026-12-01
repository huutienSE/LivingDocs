package com.livingdocs.identity.controller;

import com.livingdocs.identity.dto.response.SuccessResponse;
import com.livingdocs.identity.dto.response.TenantMembershipResponse;
import com.livingdocs.identity.model.SuccessCode;
import com.livingdocs.identity.service.TenantAdministrationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class TenantMembershipController {
    private final TenantAdministrationService service;

    @GetMapping("/api/v1/tenants/{tenantId}/memberships")
    @Operation(operationId = "api023_get", security = @SecurityRequirement(name = "bearerAuth"))
    public ResponseEntity<SuccessResponse<List<TenantMembershipResponse>>> list(
            @AuthenticationPrincipal Jwt user, @PathVariable UUID tenantId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.TENANT_MEMBERS_LOADED,
                        service.listMembers(UUID.fromString(user.getSubject()), tenantId)));
    }

    @DeleteMapping("/api/v1/tenants/{tenantId}/memberships/{membershipId}")
    @Operation(operationId = "liv163_tenant_member_revoke", security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "204", description = "Tenant membership revoked")
    public ResponseEntity<Void> revoke(@AuthenticationPrincipal Jwt user,
            @PathVariable UUID tenantId, @PathVariable UUID membershipId) {
        service.revokeMember(UUID.fromString(user.getSubject()), tenantId, membershipId);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
