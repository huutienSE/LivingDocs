package com.livingdocs.identity.controller;

import com.livingdocs.identity.dto.request.PlatformProvisioningDecisionRequest;
import com.livingdocs.identity.dto.response.PlatformProvisioningDecisionView;
import com.livingdocs.identity.dto.response.PlatformProvisioningRequestPage;
import com.livingdocs.identity.dto.response.ProblemResponse;
import com.livingdocs.identity.dto.response.SuccessResponse;
import com.livingdocs.identity.exception.GlobalExceptionHandler;
import com.livingdocs.identity.model.SuccessCode;
import com.livingdocs.identity.service.PlatformProvisioningRequestService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/platform/tenant-provisioning-requests", produces = MediaType.APPLICATION_JSON_VALUE)
public class PlatformProvisioningRequestController {
    private static final String PROBLEM = "application/problem+json";
    private final PlatformProvisioningRequestService service;

    @GetMapping
    @Operation(operationId = "api013_get", summary = "List Tenant Provisioning Requests for Platform Administration",
            security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Platform provisioning queue", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "Invalid filter or page",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "401", description = "Unauthenticated",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "403", description = "Platform queue permission required",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "500", description = "Unable to read the queue",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    public ResponseEntity<SuccessResponse<PlatformProvisioningRequestPage>> list(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "PENDING") PlatformProvisioningRequestPage.Status status,
            @Parameter(schema = @Schema(minimum = "0")) @RequestParam(defaultValue = "0") int page,
            @Parameter(schema = @Schema(minimum = "1", maximum = "100"))
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(
                SuccessCode.PLATFORM_PROVISIONING_REQUESTS_LOADED,
                service.list(UUID.fromString(jwt.getSubject()), status, page, size)));
    }

    @PostMapping(path = "/{requestId}/decisions", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api014_post", summary = "Approve or reject a Tenant Provisioning Request",
            security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Decision recorded or replayed", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "Invalid decision, request ID or key",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "401", description = "Unauthenticated",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "403", description = "Platform decision permission required",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "404", description = "Request does not exist",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "409", description = "Key, status, version or requester eligibility conflict",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "415", description = "Unsupported media type",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "500", description = "Unable to record the decision",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    public ResponseEntity<SuccessResponse<PlatformProvisioningDecisionView>> decide(
            @AuthenticationPrincipal Jwt jwt, @PathVariable UUID requestId,
            @Parameter(schema = @Schema(type = "string", format = "uuid"))
            @RequestHeader("Idempotency-Key") String header, @Valid @RequestBody PlatformProvisioningDecisionRequest body,
            HttpServletRequest request) {
        UUID key = UUID.fromString(header);
        if (!key.toString().equalsIgnoreCase(header)) throw new IllegalArgumentException("Invalid decision key");
        String correlationId = GlobalExceptionHandler.correlationId(request);
        var decision = service.decide(UUID.fromString(jwt.getSubject()), requestId, key, body, correlationId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Correlation-ID", correlationId)
                .body(SuccessResponse.of(SuccessCode.PLATFORM_PROVISIONING_REQUEST_DECIDED, decision));
    }
}
