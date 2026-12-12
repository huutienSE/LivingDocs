package com.livingdocs.model;

import java.util.UUID;
import lombok.Getter;

/** Query parameters for API-049 repository connection detail lookup. */
@Getter
public class RepositoryConnectionDetailQuery {
    private final GitHubAuthorizationUser actor;
    private final UUID repositoryConnectionId;
    private final String correlationId;

    public RepositoryConnectionDetailQuery(
            GitHubAuthorizationUser actor,
            UUID repositoryConnectionId,
            String correlationId) {
        this.actor = actor;
        this.repositoryConnectionId = repositoryConnectionId;
        this.correlationId = correlationId;
    }
}
