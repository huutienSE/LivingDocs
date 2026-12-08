package com.livingdocs.identity.controller;

import com.livingdocs.identity.dto.request.InviteTenantMemberRequest;
import com.livingdocs.identity.dto.response.SuccessResponse;
import com.livingdocs.identity.dto.response.TenantInvitationResponse;
import com.livingdocs.identity.dto.response.OwnerInvitationPageResponse;
import com.livingdocs.identity.model.SuccessCode;
import com.livingdocs.identity.service.TenantInvitationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class TenantInvitationController {
    private final TenantInvitationService service;

    @GetMapping("/api/v1/tenants/{tenantId}/invitations")
    @Operation(operationId = "liv187_owner_invitations", security = @SecurityRequirement(name = "bearerAuth"))
    public ResponseEntity<SuccessResponse<OwnerInvitationPageResponse>> listForOwner(
            @AuthenticationPrincipal Jwt user, @PathVariable UUID tenantId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.TENANT_INVITATIONS_LOADED,
                        service.listForOwner(actor(user), tenantId, page, size)));
    }

    @PostMapping("/api/v1/tenants/{tenantId}/invitations")
    @Operation(operationId = "api019_post", security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "202", description = "Generic invitation request receipt")
    public ResponseEntity<SuccessResponse<Void>> invite(@AuthenticationPrincipal Jwt user,
            @PathVariable UUID tenantId, @Valid @RequestBody InviteTenantMemberRequest body) {
        service.invite(actor(user), tenantId, body.getEmail());
        return ResponseEntity.status(HttpStatus.ACCEPTED).cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.TENANT_INVITATION_RECEIVED, null));
    }

    @PostMapping("/api/v1/tenants/{tenantId}/invitations/cancel")
    @Operation(operationId = "liv163_invitation_cancel", security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "202", description = "Generic cancellation receipt")
    public ResponseEntity<SuccessResponse<Void>> cancel(@AuthenticationPrincipal Jwt user,
            @PathVariable UUID tenantId, @Valid @RequestBody InviteTenantMemberRequest body) {
        service.cancel(actor(user), tenantId, body.getEmail());
        return ResponseEntity.status(HttpStatus.ACCEPTED).cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.TENANT_INVITATION_RECEIVED, null));
    }

    @GetMapping("/api/v1/users/me/tenant-invitations")
    @Operation(operationId = "liv163_invitation_list_own", security = @SecurityRequirement(name = "bearerAuth"))
    public ResponseEntity<SuccessResponse<List<TenantInvitationResponse>>> listOwn(
            @AuthenticationPrincipal Jwt user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.TENANT_INVITATIONS_LOADED,
                        service.listOwn(actor(user))));
    }

    @PostMapping("/api/v1/users/me/tenant-invitations/{invitationId}/accept")
    @Operation(operationId = "liv163_invitation_accept", security = @SecurityRequirement(name = "bearerAuth"))
    public ResponseEntity<SuccessResponse<Map<String, UUID>>> accept(@AuthenticationPrincipal Jwt user,
            @PathVariable UUID invitationId) {
        UUID membershipId = service.accept(actor(user), invitationId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.TENANT_INVITATION_ACCEPTED,
                        Map.of("membershipId", membershipId)));
    }

    private UUID actor(Jwt user) {
        return UUID.fromString(user.getSubject());
    }
}
