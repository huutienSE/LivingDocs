package com.livingdocs.identity.controller;

import com.livingdocs.identity.dto.request.PlatformAdminAssignmentRequest;
import com.livingdocs.identity.dto.request.PlatformIdentityStatusRequest;
import com.livingdocs.identity.dto.request.PlatformTenantStatusRequest;
import com.livingdocs.identity.dto.response.PlatformAdminAuditEventView;
import com.livingdocs.identity.dto.response.PlatformCursorPage;
import com.livingdocs.identity.dto.response.PlatformIdentityView;
import com.livingdocs.identity.dto.response.PlatformOverviewView;
import com.livingdocs.identity.dto.response.PlatformTenantView;
import com.livingdocs.identity.dto.response.ProblemResponse;
import com.livingdocs.identity.dto.response.SuccessResponse;
import com.livingdocs.identity.exception.GlobalExceptionHandler;
import com.livingdocs.identity.model.SuccessCode;
import com.livingdocs.identity.security.AccessTokenLifecycleGuard;
import com.livingdocs.identity.service.PlatformAdministrationService;
import com.livingdocs.identity.service.PlatformAdministrationService.Actor;
import com.livingdocs.identity.service.PlatformAdministrationService.AuditQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/platform", produces = MediaType.APPLICATION_JSON_VALUE)
@RequiredArgsConstructor
@ApiResponse(responseCode = "400", description = "Invalid request",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class)))
@ApiResponse(responseCode = "401", description = "Unauthenticated or access token revoked",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class)))
@ApiResponse(responseCode = "403", description = "Platform permission required",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class)))
@ApiResponse(responseCode = "503", description = "Authority unavailable",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class)))
public class PlatformAdministrationController {
    private final PlatformAdministrationService service;

    @GetMapping(path = "/overview")
    @Operation(operationId = "api173_get", summary = "Read the S01 Platform overview",
            security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Successful result", useReturnTypeSchema = true,
            headers = @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")))
    public ResponseEntity<SuccessResponse<PlatformOverviewView>> overview(@AuthenticationPrincipal Jwt jwt) {
        return response(SuccessCode.PLATFORM_OVERVIEW_LOADED,
                service.overview(actor(jwt)));
    }

    @GetMapping(path = "/tenants")
    @Operation(operationId = "api174_get", summary = "List Platform Tenants",
            security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Successful result", useReturnTypeSchema = true,
            headers = @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")))
    public ResponseEntity<SuccessResponse<PlatformCursorPage<PlatformTenantView.Summary>>> tenants(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) PlatformTenantStatusRequest.Status status,
            @RequestParam(required = false) @Size(max = 100) String q,
            @RequestParam(required = false) @Size(max = 256) String cursor,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return response(SuccessCode.PLATFORM_TENANTS_LOADED,
                service.tenants(actor(jwt), status, q, cursor, size));
    }

    @GetMapping(path = "/tenants/{tenantId}")
    @Operation(operationId = "api175_get", summary = "Read a Platform Tenant",
            security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Successful result", useReturnTypeSchema = true,
            headers = @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")))
    @ApiResponse(responseCode = "404", description = "Target not found",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class)))
    public ResponseEntity<SuccessResponse<PlatformTenantView>> tenant(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID tenantId) {
        return response(SuccessCode.PLATFORM_TENANT_LOADED,
                service.tenant(actor(jwt), tenantId));
    }

    @PutMapping(path = "/tenants/{tenantId}/status", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api176_put", summary = "Suspend or reactivate a Tenant",
            security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Successful result", useReturnTypeSchema = true,
            headers = @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")))
    @ApiResponse(responseCode = "404", description = "Target not found",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "409", description = "Version or business conflict",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "415", description = "Unsupported media type",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class)))
    public ResponseEntity<SuccessResponse<PlatformTenantView.StatusResult>> tenantStatus(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID tenantId, @Valid @RequestBody PlatformTenantStatusRequest request,
            HttpServletRequest http) {
        return response(SuccessCode.PLATFORM_TENANT_STATUS_SET,
                service.setTenantStatus(actor(jwt), tenantId, request, GlobalExceptionHandler.correlationId(http)));
    }

    @GetMapping(path = "/identities")
    @Operation(operationId = "api177_get", summary = "List Platform Identities",
            security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Successful result", useReturnTypeSchema = true,
            headers = @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")))
    public ResponseEntity<SuccessResponse<PlatformCursorPage<PlatformIdentityView.Summary>>> identities(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) PlatformIdentityView.Status status,
            @RequestParam(required = false) @Size(max = 320) String email,
            @RequestParam(required = false) @Size(max = 256) String cursor,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return response(SuccessCode.PLATFORM_IDENTITIES_LOADED,
                service.identities(actor(jwt), status, email, cursor, size));
    }

    @GetMapping(path = "/identities/{identityId}")
    @Operation(operationId = "api178_get", summary = "Read a Platform Identity",
            security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Successful result", useReturnTypeSchema = true,
            headers = @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")))
    @ApiResponse(responseCode = "404", description = "Target not found",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class)))
    public ResponseEntity<SuccessResponse<PlatformIdentityView>> identity(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID identityId) {
        return response(SuccessCode.PLATFORM_IDENTITY_LOADED,
                service.identity(actor(jwt), identityId));
    }

    @PutMapping(path = "/identities/{identityId}/status", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api179_put", summary = "Disable or enable an Identity",
            security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Successful result", useReturnTypeSchema = true,
            headers = @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")))
    @ApiResponse(responseCode = "404", description = "Target not found",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "409", description = "Version or business conflict",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "415", description = "Unsupported media type",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class)))
    public ResponseEntity<SuccessResponse<PlatformIdentityView.StatusResult>> identityStatus(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID identityId, @Valid @RequestBody PlatformIdentityStatusRequest request,
            HttpServletRequest http) {
        return response(SuccessCode.PLATFORM_IDENTITY_STATUS_SET,
                service.setIdentityStatus(actor(jwt), identityId, request, GlobalExceptionHandler.correlationId(http)));
    }

    @PutMapping(path = "/identities/{identityId}/platform-admin", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api180_put", summary = "Grant or revoke Platform Admin",
            security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Successful result", useReturnTypeSchema = true,
            headers = @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")))
    @ApiResponse(responseCode = "404", description = "Target not found",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "409", description = "Version or business conflict",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "415", description = "Unsupported media type",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class)))
    public ResponseEntity<SuccessResponse<PlatformIdentityView.AssignmentResult>> platformAdmin(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID identityId, @Valid @RequestBody PlatformAdminAssignmentRequest request,
            HttpServletRequest http) {
        return response(SuccessCode.PLATFORM_ADMIN_ASSIGNMENT_SET,
                service.setPlatformAdmin(actor(jwt), identityId, request, GlobalExceptionHandler.correlationId(http)));
    }

    @GetMapping(path = "/s01/audit-events")
    @Operation(operationId = "api181_get", summary = "List S01 Platform administrative audit events",
            security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Successful result", useReturnTypeSchema = true,
            headers = @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = "no-store")))
    public ResponseEntity<SuccessResponse<PlatformCursorPage<PlatformAdminAuditEventView>>> audit(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) @Size(max = 64) String action,
            @RequestParam(required = false) UUID actorIdentityId,
            @RequestParam(required = false) PlatformAdminAuditEventView.TargetKind targetKind,
            @RequestParam(required = false) UUID targetId,
            @RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to,
            @RequestParam(required = false) @Size(max = 256) String cursor,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return response(SuccessCode.PLATFORM_ADMIN_AUDIT_LOADED,
                service.audit(actor(jwt), new AuditQuery(action, actorIdentityId, targetKind, targetId, from, to, cursor, size)));
    }

    private static Actor actor(Jwt jwt) {
        return new Actor(UUID.fromString(jwt.getSubject()), AccessTokenLifecycleGuard.authnVersion(jwt));
    }

    private static <T> ResponseEntity<SuccessResponse<T>> response(SuccessCode code, T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(code, data));
    }
}
