package com.livingdocs.controller;

import com.livingdocs.dto.request.RepositoryConnectRequest;
import com.livingdocs.dto.response.RepositoryConnectionView;
import com.livingdocs.dto.response.SuccessResponse;
import com.livingdocs.mapper.RepositoryConnectionMapper;
import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.model.RepositoryConnectCommand;
import com.livingdocs.model.RepositoryConnectOutcome;
import com.livingdocs.model.RepositoryConnectResult;
import com.livingdocs.model.SuccessCode;
import com.livingdocs.security.GitHubAuthorizationDeadlineFilter;
import com.livingdocs.security.SourceCorrelationFilter;
import com.livingdocs.service.RepositoryConnectionService;
import com.livingdocs.service.impl.GitHubAuthorizationRequestExecutor;
import io.swagger.v3.oas.annotations.Operation;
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
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Public HTTP endpoint API-047 connecting a verified GitHub repository to a LivingDocs Workspace. */
@RestController
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
public class RepositoryConnectionController {

    private final RepositoryConnectionService service;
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
}
