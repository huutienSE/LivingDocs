package com.livingdocs.service;

import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.model.RepositoryConnectionReadAuthorization;
import com.livingdocs.model.S01AccessSnapshot;
import java.util.UUID;

/** Resolves fresh S01 read permission, access level, and effective repository scope for API-048 and API-049 (D01, Q1-B1). */
public interface S01RepositoryConnectionReadAuthority {
    RepositoryConnectionReadAuthorization authorizeRead(
            GitHubAuthorizationUser actor,
            UUID workspaceId,
            String correlationId);

    S01AccessSnapshot readSnapshot(
            GitHubAuthorizationUser actor,
            String correlationId);

    RepositoryConnectionReadAuthorization authorizeWorkspaceFromSnapshot(
            S01AccessSnapshot snapshot,
            GitHubAuthorizationUser actor,
            UUID workspaceId);
}
