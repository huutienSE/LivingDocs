package com.livingdocs.service;

import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.model.RepositoryConnectionReadAuthorization;
import java.util.UUID;

/** Resolves fresh S01 read permission, access level, and effective repository scope for API-048 (D01, Q1-B1). */
public interface S01RepositoryConnectionReadAuthority {
    RepositoryConnectionReadAuthorization authorizeRead(
            GitHubAuthorizationUser actor,
            UUID workspaceId,
            String correlationId);
}
