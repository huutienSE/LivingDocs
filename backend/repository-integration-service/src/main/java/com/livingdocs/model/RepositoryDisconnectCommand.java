package com.livingdocs.model;

import java.util.UUID;
import lombok.Getter;

/** Domain command for API-050 controlled repository disconnection. */
@Getter
public final class RepositoryDisconnectCommand {
    private final GitHubAuthorizationUser actor;
    private final UUID repositoryConnectionId;
    private final String reason;
    private final String correlationId;

    public RepositoryDisconnectCommand(
            GitHubAuthorizationUser actor,
            UUID repositoryConnectionId,
            String reason,
            String correlationId) {
        this.actor = actor;
        this.repositoryConnectionId = repositoryConnectionId;
        this.reason = reason;
        this.correlationId = correlationId;
    }
}
