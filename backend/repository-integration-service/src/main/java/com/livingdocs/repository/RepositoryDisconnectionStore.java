package com.livingdocs.repository;

import com.livingdocs.model.RepositoryDisconnectResult;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped persistence port for API-050 controlled repository disconnection. */
public interface RepositoryDisconnectionStore {

    record ConnectionScope(UUID workspaceId, String status) {
    }

    Optional<ConnectionScope> findScope(UUID tenantId, UUID repositoryConnectionId);

    RepositoryDisconnectResult disconnect(
            UUID tenantId,
            UUID workspaceId,
            UUID repositoryConnectionId,
            UUID actorIdentityId,
            String reason,
            String correlationId);
}
