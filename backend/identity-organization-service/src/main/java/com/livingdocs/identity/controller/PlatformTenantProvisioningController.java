package com.livingdocs.identity.controller;

import com.livingdocs.identity.dto.request.PlatformTenantProvisionRequest;
import com.livingdocs.identity.dto.response.PlatformTenantProvisionedView;
import com.livingdocs.identity.dto.response.ProblemResponse;
import com.livingdocs.identity.dto.response.SuccessResponse;
import com.livingdocs.identity.exception.GlobalExceptionHandler;
import com.livingdocs.identity.model.SuccessCode;
import com.livingdocs.identity.service.PlatformTenantProvisioningService;
import com.livingdocs.identity.service.PlatformTenantProvisioningService.Outcome;
import com.livingdocs.identity.service.PlatformTenantProvisioningService.ProvisioningFailure;
import com.livingdocs.identity.service.PlatformTenantProvisioningService.Reason;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class PlatformTenantProvisioningController {
    private static final String PROBLEM = "application/problem+json";
    private final PlatformTenantProvisioningService service;

    @PostMapping(path = "/api/v1/platform/tenants", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api015_post", summary = "Provision a Tenant and its Initial Owner",
            security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "201", description = "Tenant provisioned", useReturnTypeSchema = true,
            headers = { @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = {"no-store"})),
                    @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")) })
    @ApiResponse(responseCode = "200", description = "Provisioning replay", useReturnTypeSchema = true,
            headers = { @Header(name = "Cache-Control", schema = @Schema(type = "string", allowableValues = {"no-store"})),
                    @Header(name = "X-Correlation-ID", schema = @Schema(type = "string")) })
    @ApiResponse(responseCode = "400", description = "Invalid input",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "401", description = "Unauthenticated",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "403", description = "Platform provisioning permissions required",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "404", description = "Approved request not found",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "409", description = "Provisioning conflict or committed invalidation",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "415", description = "Unsupported media type",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "500", description = "Provisioning could not be completed",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    public ResponseEntity<SuccessResponse<PlatformTenantProvisionedView>> provision(
            @AuthenticationPrincipal Jwt jwt,
            @Parameter(schema = @Schema(type = "string", format = "uuid"))
            @RequestHeader("Idempotency-Key") String header,
            @Valid @RequestBody PlatformTenantProvisionRequest body, HttpServletRequest request) {
        UUID key = UUID.fromString(header);
        if (!key.toString().equalsIgnoreCase(header)) throw new IllegalArgumentException("Invalid provisioning key");
        String correlationId = GlobalExceptionHandler.correlationId(request);
        var result = service.provision(UUID.fromString(jwt.getSubject()), key, body, correlationId);
        // The service transaction has committed before mapping an invalidation to HTTP 409.
        if (result.outcome() == Outcome.INVALIDATED) throw new ProvisioningFailure(Reason.INVALIDATED);
        var view = new PlatformTenantProvisionedView(result.requestId(), result.tenantId(), result.tenantName(),
                "ACTIVE", result.ownerIdentityId(), result.ownerMembershipId(), result.completedAt());
        return ResponseEntity.status(result.firstApplication() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore()).header("X-Correlation-ID", correlationId)
                .body(SuccessResponse.of(SuccessCode.TENANT_PROVISIONED, view));
    }
}
