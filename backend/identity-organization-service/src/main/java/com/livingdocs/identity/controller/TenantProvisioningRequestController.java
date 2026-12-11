package com.livingdocs.identity.controller;

import com.livingdocs.identity.dto.request.TenantProvisioningRequestCreate;
import com.livingdocs.identity.dto.response.ProblemResponse;
import com.livingdocs.identity.dto.response.SuccessResponse;
import com.livingdocs.identity.dto.response.TenantProvisioningRequestPage;
import com.livingdocs.identity.dto.response.TenantProvisioningRequestView;
import com.livingdocs.identity.model.SuccessCode;
import com.livingdocs.identity.service.TenantProvisioningRequestService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/tenant-provisioning-requests", produces = MediaType.APPLICATION_JSON_VALUE)
public class TenantProvisioningRequestController {
    private static final String PROBLEM = "application/problem+json";
    private final TenantProvisioningRequestService service;

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api011_post", security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "201", description = "Request created", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "200", description = "Replay of the same request", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "Invalid request or key",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "401", description = "Unauthenticated",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "403", description = "Inactive Identity or Platform Administrator submitting a new request",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "409", description = "Idempotency, open request or membership conflict",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "415", description = "Unsupported media type",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    public ResponseEntity<SuccessResponse<TenantProvisioningRequestView>> submit(
            @AuthenticationPrincipal Jwt user,
            @Parameter(schema = @Schema(type = "string", format = "uuid"))
            @RequestHeader("Idempotency-Key") String header, @Valid @RequestBody TenantProvisioningRequestCreate body) {
        UUID key = UUID.fromString(header);
        if (!key.toString().equalsIgnoreCase(header)) throw new IllegalArgumentException("Invalid request key");
        var result = service.submit(UUID.fromString(user.getSubject()), key, body);
        return ResponseEntity.status(result.firstApplication() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.TENANT_PROVISIONING_REQUEST_CREATED, result.request()));
    }

    @GetMapping("/me")
    @Operation(operationId = "api012_get", security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Own requests", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "Invalid pagination",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "401", description = "Unauthenticated",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "403", description = "Inactive Identity",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    public ResponseEntity<SuccessResponse<TenantProvisioningRequestPage>> listOwn(
            @AuthenticationPrincipal Jwt user,
            @Parameter(schema = @Schema(minimum = "0")) @RequestParam(defaultValue = "0") int page,
            @Parameter(schema = @Schema(minimum = "1", maximum = "100")) @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                SuccessResponse.of(SuccessCode.TENANT_PROVISIONING_REQUESTS_LOADED,
                        service.listOwn(UUID.fromString(user.getSubject()), page, size)));
    }
}
