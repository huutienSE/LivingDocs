package com.livingdocs.controller;

import com.livingdocs.config.RepositoryConnectionListProperties;
import com.livingdocs.dto.request.RepositoryConnectRequest;
import com.livingdocs.dto.request.RepositoryDisconnectRequest;
import com.livingdocs.dto.request.RepositoryReauthorizeRequest;
import com.livingdocs.dto.response.RepositoryConnectionDetailView;
import com.livingdocs.dto.response.RepositoryConnectionListView;
import com.livingdocs.dto.response.RepositoryConnectionView;
import com.livingdocs.dto.response.RepositoryDisconnectionView;
import com.livingdocs.dto.response.RepositoryReauthorizationView;
import com.livingdocs.dto.response.SuccessResponse;
import com.livingdocs.exception.GitHubAuthorizationException;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.mapper.RepositoryConnectionMapper;
import com.livingdocs.model.GitHubAuthorizationError;
import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.model.RepositoryConnectCommand;
import com.livingdocs.model.RepositoryConnectOutcome;
import com.livingdocs.model.RepositoryConnectResult;
import com.livingdocs.model.RepositoryConnectionDetailQuery;
import com.livingdocs.model.RepositoryConnectionDetailResult;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryConnectionListQuery;
import com.livingdocs.model.RepositoryConnectionListResult;
import com.livingdocs.model.RepositoryDisconnectCommand;
import com.livingdocs.model.RepositoryDisconnectOutcome;
import com.livingdocs.model.RepositoryDisconnectResult;
import com.livingdocs.model.RepositoryReauthorizeCommand;
import com.livingdocs.model.RepositoryReauthorizeResult;
import com.livingdocs.model.SuccessCode;
import com.livingdocs.security.GitHubAuthorizationDeadlineFilter;
import com.livingdocs.security.SourceCorrelationFilter;
import com.livingdocs.service.RepositoryConnectionQueryService;
import com.livingdocs.service.RepositoryConnectionService;
import com.livingdocs.service.RepositoryDisconnectionService;
import com.livingdocs.service.RepositoryReauthorizationService;
import com.livingdocs.service.impl.GitHubAuthorizationRequestExecutor;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Public HTTP endpoints API-047 (connect) and API-048 (list) for Workspace repository connections. */
@RestController
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
public class RepositoryConnectionController {

    private static final Pattern NON_NEGATIVE_INT = Pattern.compile("^[0-9]{1,10}$");

    private final RepositoryConnectionService service;
    private final RepositoryConnectionQueryService queryService;
    private final RepositoryDisconnectionService disconnectionService;
    private final RepositoryReauthorizationService reauthorizationService;
    private final RepositoryConnectionListProperties listProperties;
    private final RepositoryConnectionMapper mapper;
    private final GitHubAuthorizationRequestExecutor requests;

    @PostMapping(
            value = "/api/v1/workspaces/{workspaceId}/repository-connections",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api047_post", summary = "Connect a verified GitHub repository to a Workspace")
    public ResponseEntity<SuccessResponse<RepositoryConnectionView>> connect(
            @PathVariable String workspaceId,
            @Valid @RequestBody RepositoryConnectRequest body,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        var actor = new GitHubAuthorizationUser(UUID.fromString(jwt.getSubject()), jwt.getTokenValue());
        String correlation = (String) request.getAttribute(SourceCorrelationFilter.ATTRIBUTE);
        var command = new RepositoryConnectCommand(
                actor,
                UUID.fromString(workspaceId),
                UUID.fromString(body.getAuthorizationContextId()),
                body.getInstallationId(),
                body.getInstallationPage(),
                body.getGithubRepositoryId(),
                body.getRepositoryPage(),
                correlation);

        RepositoryConnectResult result = requests.execute(
                GitHubAuthorizationDeadlineFilter.deadline(request),
                () -> service.connect(command));

        boolean created = result.getOutcome() == RepositoryConnectOutcome.CREATED;
        HttpStatus status = created ? HttpStatus.CREATED : HttpStatus.OK;
        SuccessCode code = created ? SuccessCode.REPOSITORY_CONNECTION_CREATED : SuccessCode.REPOSITORY_CONNECTION_REUSED;
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(code, mapper.toView(result)));
    }

    /**
     * Lists authorized repository connections for a Workspace (API-048):
     * 1) Validates page/size strictly against RepositoryConnectionListProperties (no silent clamp),
     * 2) Runs RepositoryConnectionQueryService.list under GET request deadline [Reused: GitHubAuthorizationRequestExecutor.execute],
     * 3) Projects Consumer (4 fields) vs Admin (8 fields) via RepositoryConnectionMapper.toListView.
     */
    @GetMapping(
            value = "/api/v1/workspaces/{workspaceId}/repository-connections",
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api048_get", summary = "List connected repositories in a Workspace")
    public ResponseEntity<SuccessResponse<RepositoryConnectionListView>> list(
            @PathVariable String workspaceId,
            @RequestParam(name = "page", required = false) String rawPage,
            @RequestParam(name = "size", required = false) String rawSize,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        int page = parsePage(rawPage);
        boolean defaultSizeUsed = (rawSize == null);
        int size = defaultSizeUsed
                ? listProperties.getDefaultPageSize()
                : parseSize(rawSize, listProperties.getMaxPageSize());

        var actor = new GitHubAuthorizationUser(UUID.fromString(jwt.getSubject()), jwt.getTokenValue());
        String correlation = (String) request.getAttribute(SourceCorrelationFilter.ATTRIBUTE);
        var query = new RepositoryConnectionListQuery(
                actor,
                UUID.fromString(workspaceId),
                page,
                size,
                defaultSizeUsed,
                correlation);

        RepositoryConnectionListResult result;
        try {
            // [Reused: GitHubAuthorizationRequestExecutor.execute] Bounded virtual-thread execution under GET deadline
            result = requests.execute(
                    GitHubAuthorizationDeadlineFilter.deadline(request),
                    () -> queryService.list(query));
        } catch (GitHubAuthorizationException ex) {
            if (ex.getError() == GitHubAuthorizationError.UNAUTHENTICATED) {
                throw new RepositoryConnectionException(RepositoryConnectionError.UNAUTHENTICATED);
            }
            if (ex.getError() == GitHubAuthorizationError.INVALID_REQUEST) {
                throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
            }
            if (ex.getError() == GitHubAuthorizationError.WORKSPACE_NOT_FOUND) {
                throw new RepositoryConnectionException(RepositoryConnectionError.WORKSPACE_NOT_FOUND);
            }
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.REPOSITORY_CONNECTIONS_LISTED, mapper.toListView(result)));
    }

    /**
     * Reads stored status and ownership projection of a single repository connection (API-049):
     * enforces S01 workspace/grant scope and returns Consumer vs Admin detail view without triggering Grants or live GitHub checks.
     */
    @GetMapping(
            value = "/api/v1/repositories/{repositoryId}/connection",
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api049_get", summary = "Get repository connection status and ownership")
    public ResponseEntity<SuccessResponse<RepositoryConnectionDetailView>> getDetail(
            @PathVariable String repositoryId,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        var actor = new GitHubAuthorizationUser(UUID.fromString(jwt.getSubject()), jwt.getTokenValue());
        String correlation = (String) request.getAttribute(SourceCorrelationFilter.ATTRIBUTE);
        var query = new RepositoryConnectionDetailQuery(
                actor,
                UUID.fromString(repositoryId),
                correlation);

        RepositoryConnectionDetailResult result;
        try {
            result = requests.execute(
                    GitHubAuthorizationDeadlineFilter.deadline(request),
                    () -> queryService.getDetail(query));
        } catch (GitHubAuthorizationException ex) {
            if (ex.getError() == GitHubAuthorizationError.UNAUTHENTICATED) {
                throw new RepositoryConnectionException(RepositoryConnectionError.UNAUTHENTICATED);
            }
            if (ex.getError() == GitHubAuthorizationError.INVALID_REQUEST) {
                throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
            }
            if (ex.getError() == GitHubAuthorizationError.WORKSPACE_NOT_FOUND) {
                throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_NOT_FOUND);
            }
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.REPOSITORY_CONNECTION_READ, mapper.toDetailView(result)));
    }

    /**
     * Controlled repository disconnection (API-050):
     * transitions repository connection to DISCONNECTED (idempotently), advances revisions,
     * records append-only audit, and preserves shared GitHub installations and history.
     */
    @PostMapping(
            value = "/api/v1/repositories/{repositoryId}/disconnections",
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api050_post", summary = "Disconnect a repository connection from a Workspace")
    public ResponseEntity<SuccessResponse<RepositoryDisconnectionView>> disconnect(
            @PathVariable String repositoryId,
            @Valid @RequestBody(required = false) RepositoryDisconnectRequest body,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        String reason = normalizeReason(body == null ? null : body.getReason());
        var actor = new GitHubAuthorizationUser(UUID.fromString(jwt.getSubject()), jwt.getTokenValue());
        String correlation = (String) request.getAttribute(SourceCorrelationFilter.ATTRIBUTE);
        var command = new RepositoryDisconnectCommand(
                actor,
                UUID.fromString(repositoryId),
                reason,
                correlation);

        RepositoryDisconnectResult result;
        try {
            result = requests.execute(
                    GitHubAuthorizationDeadlineFilter.deadline(request),
                    () -> disconnectionService.disconnect(command));
        } catch (GitHubAuthorizationException ex) {
            if (ex.getError() == GitHubAuthorizationError.UNAUTHENTICATED) {
                throw new RepositoryConnectionException(RepositoryConnectionError.UNAUTHENTICATED);
            }
            if (ex.getError() == GitHubAuthorizationError.INVALID_REQUEST) {
                throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
            }
            if (ex.getError() == GitHubAuthorizationError.FORBIDDEN_SCOPE) {
                throw new RepositoryConnectionException(RepositoryConnectionError.FORBIDDEN_SCOPE);
            }
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }

        SuccessCode code = result.getOutcome() == RepositoryDisconnectOutcome.DISCONNECTED
                ? SuccessCode.REPOSITORY_CONNECTION_DISCONNECTED
                : SuccessCode.REPOSITORY_CONNECTION_ALREADY_DISCONNECTED;
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(code, mapper.toDisconnectionView(result)));
    }

    /**
     * Controlled repository reauthorization (API-051):
     * verifies S01 workspace authority and GitHub App evidence against immutable externalRepoId,
     * transitions repository connection back to ACTIVE, advances revisions, and records audit.
     */
    @PostMapping(
            value = "/api/v1/repositories/{repositoryId}/reauthorizations",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api051_post", summary = "Reauthorize a repository connection with GitHub")
    public ResponseEntity<SuccessResponse<RepositoryReauthorizationView>> reauthorize(
            @PathVariable String repositoryId,
            @Valid @RequestBody RepositoryReauthorizeRequest body,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        var actor = new GitHubAuthorizationUser(UUID.fromString(jwt.getSubject()), jwt.getTokenValue());
        String correlation = (String) request.getAttribute(SourceCorrelationFilter.ATTRIBUTE);
        var command = new RepositoryReauthorizeCommand(
                actor,
                UUID.fromString(repositoryId),
                UUID.fromString(body.getAuthorizationContextId()),
                body.getInstallationId(),
                body.getInstallationPage(),
                body.getGithubRepositoryId(),
                body.getRepositoryPage(),
                correlation);

        RepositoryReauthorizeResult result;
        try {
            result = requests.execute(
                    GitHubAuthorizationDeadlineFilter.deadline(request),
                    () -> reauthorizationService.reauthorize(command));
        } catch (GitHubAuthorizationException ex) {
            if (ex.getError() == GitHubAuthorizationError.UNAUTHENTICATED) {
                throw new RepositoryConnectionException(RepositoryConnectionError.UNAUTHENTICATED);
            }
            if (ex.getError() == GitHubAuthorizationError.INVALID_REQUEST) {
                throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
            }
            if (ex.getError() == GitHubAuthorizationError.FORBIDDEN_SCOPE) {
                throw new RepositoryConnectionException(RepositoryConnectionError.FORBIDDEN_SCOPE);
            }
            throw new RepositoryConnectionException(RepositoryConnectionError.GITHUB_VERIFICATION_UNAVAILABLE);
        }

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.REPOSITORY_CONNECTION_REAUTHORIZED, mapper.toReauthorizationView(result)));
    }

    private static String normalizeReason(String rawReason) {
        if (rawReason == null) {
            return null;
        }
        String trimmed = rawReason.trim();
        if (trimmed.isEmpty() || trimmed.length() > 500) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }
        return trimmed;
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

    private static int parseSize(String rawSize, int maxPageSize) {
        if (!NON_NEGATIVE_INT.matcher(rawSize).matches()) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }
        long parsed = Long.parseLong(rawSize);
        if (parsed < 1L || parsed > maxPageSize) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }
        return (int) parsed;
    }
}
