package com.livingdocs.controller;

import com.livingdocs.dto.response.PullRequestDetailView;
import com.livingdocs.dto.response.PullRequestListView;
import com.livingdocs.dto.response.SuccessResponse;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.SuccessCode;
import com.livingdocs.security.GitHubAuthorizationDeadlineFilter;
import com.livingdocs.security.SourceCorrelationFilter;
import com.livingdocs.service.RepositorySourceBrowserService;
import com.livingdocs.service.impl.GitHubAuthorizationRequestExecutor;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Public repository source browser endpoints: API-053 (PR list), API-054 (PR diff), API-055 (commits & commit diff). */
@RestController
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
public class RepositorySourceBrowserController {

    private static final Pattern NON_NEGATIVE_INT = Pattern.compile("^[0-9]{1,10}$");
    private static final Pattern SHA_PATTERN = Pattern.compile("^(?!0{40}$)[0-9a-fA-F]{40}$");
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 50;

    private final RepositorySourceBrowserService service;
    private final GitHubAuthorizationRequestExecutor requests;

    @GetMapping(
            value = "/api/v1/repositories/{repositoryId}/pull-requests",
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api053_get", summary = "List pull requests for a connected repository")
    public ResponseEntity<SuccessResponse<PullRequestListView>> listPullRequests(
            @PathVariable String repositoryId,
            @RequestParam(name = "state", required = false) String rawState,
            @RequestParam(name = "page", required = false) String rawPage,
            @RequestParam(name = "size", required = false) String rawSize,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        String state = rawState == null ? "open" : rawState;
        int page = parsePage(rawPage);
        int size = rawSize == null ? DEFAULT_PAGE_SIZE : parseSize(rawSize);
        var actor = actor(jwt);
        String correlation = (String) request.getAttribute(SourceCorrelationFilter.ATTRIBUTE);
        var result = requests.execute(
                GitHubAuthorizationDeadlineFilter.deadline(request),
                () -> service.listPullRequests(actor, UUID.fromString(repositoryId), state, page, size, correlation));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.PULL_REQUESTS_LISTED, result));
    }

    @GetMapping(
            value = "/api/v1/repositories/{repositoryId}/pull-requests/{prNumber}",
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api054_get", summary = "Read pull request detail and bounded changed file diffs")
    public ResponseEntity<SuccessResponse<PullRequestDetailView>> getPullRequest(
            @PathVariable String repositoryId,
            @PathVariable String prNumber,
            @RequestParam(name = "includeFiles", required = false) String rawIncludeFiles,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        int parsedPrNumber = parsePositiveInt(prNumber);
        boolean includeFiles = parseBoolean(rawIncludeFiles, true);
        var actor = actor(jwt);
        String correlation = (String) request.getAttribute(SourceCorrelationFilter.ATTRIBUTE);
        var result = requests.execute(
                GitHubAuthorizationDeadlineFilter.deadline(request),
                () -> service.getPullRequest(actor, UUID.fromString(repositoryId), parsedPrNumber, includeFiles, correlation));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.PULL_REQUEST_READ, result));
    }

    @GetMapping(
            value = "/api/v1/repositories/{repositoryId}/commits",
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api055_get", summary = "List commits for a branch/ref or inspect a single commit diff via ?sha=")
    public ResponseEntity<SuccessResponse<?>> getCommits(
            @PathVariable String repositoryId,
            @RequestParam(name = "ref", required = false) String ref,
            @RequestParam(name = "sha", required = false) String sha,
            @RequestParam(name = "includeFiles", required = false) String rawIncludeFiles,
            @RequestParam(name = "page", required = false) String rawPage,
            @RequestParam(name = "size", required = false) String rawSize,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        var actor = actor(jwt);
        String correlation = (String) request.getAttribute(SourceCorrelationFilter.ATTRIBUTE);
        UUID repoUuid = UUID.fromString(repositoryId);
        if (sha != null) {
            if (ref != null || !SHA_PATTERN.matcher(sha).matches()) {
                throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
            }
            boolean includeFiles = parseBoolean(rawIncludeFiles, true);
            var detail = requests.execute(
                    GitHubAuthorizationDeadlineFilter.deadline(request),
                    () -> service.getCommit(actor, repoUuid, sha, includeFiles, correlation));
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(SuccessResponse.of(SuccessCode.COMMIT_READ, detail));
        }
        int page = parsePage(rawPage);
        int size = rawSize == null ? DEFAULT_PAGE_SIZE : parseSize(rawSize);
        var list = requests.execute(
                GitHubAuthorizationDeadlineFilter.deadline(request),
                () -> service.listCommits(actor, repoUuid, ref, page, size, correlation));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.COMMITS_LISTED, list));
    }

    private static GitHubAuthorizationUser actor(Jwt jwt) {
        return new GitHubAuthorizationUser(UUID.fromString(jwt.getSubject()), jwt.getTokenValue());
    }

    private static int parsePage(String rawPage) {
        if (rawPage == null) {
            return 0;
        }
        if (!NON_NEGATIVE_INT.matcher(rawPage).matches()) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }
        long parsed = Long.parseLong(rawPage);
        if (parsed > Integer.MAX_VALUE) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }
        return (int) parsed;
    }

    private static int parseSize(String rawSize) {
        if (!NON_NEGATIVE_INT.matcher(rawSize).matches()) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }
        long parsed = Long.parseLong(rawSize);
        if (parsed < 1L || parsed > MAX_PAGE_SIZE) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }
        return (int) parsed;
    }

    private static int parsePositiveInt(String rawValue) {
        if (rawValue == null || !rawValue.matches("^[1-9][0-9]{0,9}$")) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }
        long parsed = Long.parseLong(rawValue);
        if (parsed < 1L || parsed > Integer.MAX_VALUE) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }
        return (int) parsed;
    }

    private static boolean parseBoolean(String rawValue, boolean defaultValue) {
        if (rawValue == null) {
            return defaultValue;
        }
        if ("true".equals(rawValue)) {
            return true;
        }
        if ("false".equals(rawValue)) {
            return false;
        }
        throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
    }
}
