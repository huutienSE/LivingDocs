package com.livingdocs.identity.controller;

import com.livingdocs.identity.dto.request.UserProfilePatchRequest;
import com.livingdocs.identity.dto.response.NotificationPreferencesResponse;
import com.livingdocs.identity.dto.response.ProblemResponse;
import com.livingdocs.identity.dto.response.SuccessResponse;
import com.livingdocs.identity.dto.response.UserProfileResponse;
import com.livingdocs.identity.model.SuccessCode;
import com.livingdocs.identity.service.UserProfileService;
import com.livingdocs.identity.service.NotificationPreferencesService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/users/me", produces = MediaType.APPLICATION_JSON_VALUE)
public class UserAccountController {
    private static final String PROBLEM = "application/problem+json";
    private final UserProfileService profiles;
    private final NotificationPreferencesService preferences;

    @GetMapping
    @Operation(operationId = "api007_get", security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Current user profile", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "401", description = "Unauthenticated",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "403", description = "Identity inactive",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "500", description = "Internal error",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    public ResponseEntity<SuccessResponse<UserProfileResponse>> getProfile(@AuthenticationPrincipal Jwt jwt) {
        UUID identityId = UUID.fromString(jwt.getSubject());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.USER_PROFILE_LOADED, profiles.getProfile(identityId)));
    }

    @PatchMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api008_patch", security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Updated user profile", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "Invalid request",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "401", description = "Unauthenticated",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "403", description = "Identity inactive",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "415", description = "Unsupported media type",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "500", description = "Internal error",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    public ResponseEntity<SuccessResponse<UserProfileResponse>> patchProfile(
            @AuthenticationPrincipal Jwt jwt, @Valid @RequestBody UserProfilePatchRequest request) {
        UUID identityId = UUID.fromString(jwt.getSubject());
        UserProfileResponse profile = profiles.updateDisplayName(identityId, request.getDisplayName());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.USER_PROFILE_UPDATED, profile));
    }

    @GetMapping("/notification-preferences")
    @Operation(operationId = "api009_get", security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Current notification preferences", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "401", description = "Unauthenticated",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "403", description = "Identity inactive",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "500", description = "Internal error",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    public ResponseEntity<SuccessResponse<NotificationPreferencesResponse>> getPreferences(
            @AuthenticationPrincipal Jwt jwt) {
        UUID identityId = UUID.fromString(jwt.getSubject());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.NOTIFICATION_PREFERENCES_LOADED,
                        preferences.getPreferences(identityId)));
    }

    @PatchMapping(value = "/notification-preferences", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api010_patch", security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Updated notification preferences", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "Invalid request",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "401", description = "Unauthenticated",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "403", description = "Identity inactive",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "415", description = "Unsupported media type",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    @ApiResponse(responseCode = "500", description = "Internal error",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemResponse.class)))
    public ResponseEntity<SuccessResponse<NotificationPreferencesResponse>> patchPreferences(
            @AuthenticationPrincipal Jwt jwt, @RequestBody String patch) {
        UUID identityId = UUID.fromString(jwt.getSubject());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.NOTIFICATION_PREFERENCES_UPDATED,
                        preferences.patchPreferences(identityId, patch)));
    }
}
