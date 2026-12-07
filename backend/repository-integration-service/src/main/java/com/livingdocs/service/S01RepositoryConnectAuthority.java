package com.livingdocs.service;

import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.model.S01RepositoryConnectAuthorization;
import java.util.UUID;

/** Port verifying Workspace-level REPOSITORY_CONNECT authorization via S01 API-038 and API-039. */
public interface S01RepositoryConnectAuthority {
    S01RepositoryConnectAuthorization authorize(GitHubAuthorizationUser actor, UUID workspaceId, String correlationId);
}
