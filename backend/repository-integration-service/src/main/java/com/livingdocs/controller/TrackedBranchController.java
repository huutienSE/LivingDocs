package com.livingdocs.controller;

import com.livingdocs.service.TrackedBranchService;
import com.livingdocs.model.*;
import com.livingdocs.dto.response.SuccessResponse;
import com.livingdocs.security.*;
import com.livingdocs.service.impl.GitHubAuthorizationRequestExecutor;
import java.util.UUID;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import io.swagger.v3.oas.annotations.Operation;

@RestController @RequiredArgsConstructor
@RequestMapping("/api/v1/repositories/{repositoryId}/tracked-branches")
public class TrackedBranchController {
    private final TrackedBranchService service;
    private final GitHubAuthorizationRequestExecutor requests;
    @GetMapping(produces="application/json")
    @Operation(operationId="api057_get", summary="Read configured tracked branches")
    public ResponseEntity<SuccessResponse<TrackedBranchService.View>> read(@PathVariable UUID repositoryId,
            @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        var actor = new GitHubAuthorizationUser(UUID.fromString(jwt.getSubject()), jwt.getTokenValue());
        var result = requests.execute(GitHubAuthorizationDeadlineFilter.deadline(request),
                () -> service.read(actor, repositoryId, (String)request.getAttribute(SourceCorrelationFilter.ATTRIBUTE)));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(SuccessCode.TRACKED_BRANCHES_READ,result));
    }
    public record Update(String expectedConfigRevision, java.util.List<String> trackedBranches) {}
    @PutMapping(consumes="application/json", produces="application/json")
    @Operation(operationId="api058_put", summary="Replace configured tracked branches")
    public ResponseEntity<SuccessResponse<TrackedBranchService.View>> configure(@PathVariable UUID repositoryId,
            @RequestBody Update body, @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        var actor = new GitHubAuthorizationUser(UUID.fromString(jwt.getSubject()), jwt.getTokenValue());
        var result = requests.execute(GitHubAuthorizationDeadlineFilter.deadline(request), () -> service.configure(actor,
                repositoryId, body.expectedConfigRevision(),body.trackedBranches(),(String)request.getAttribute(SourceCorrelationFilter.ATTRIBUTE)));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(SuccessCode.TRACKED_BRANCHES_CONFIGURED,result));
    }
}
