package com.livingdocs.service.impl;

import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryDisconnectCommand;
import com.livingdocs.model.RepositoryDisconnectResult;
import com.livingdocs.repository.RepositoryDisconnectionStore;
import com.livingdocs.service.RepositoryDisconnectionService;
import com.livingdocs.service.S01RepositoryConnectAuthority;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Orchestrates API-050 outside any DB transaction during S01 remote calls:
 * 1) Resolve actor tenant via S01 API-038,
 * 2) Look up target repository scope under tenant RLS,
 * 3) Evaluate fresh S01 Workspace-level REPOSITORY_CONNECT authority (API-039),
 * 4) Execute atomic disconnection + audit + revision update in PostgreSQL.
 */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class RepositoryDisconnectionServiceImpl implements RepositoryDisconnectionService {

    private final S01RepositoryConnectAuthority authority;
    private final RepositoryDisconnectionStore store;

    @Override
    public RepositoryDisconnectResult disconnect(RepositoryDisconnectCommand command) {
        Objects.requireNonNull(command, "command");
        if (command.getActor() == null
                || command.getActor().getBearerToken() == null
                || command.getActor().getBearerToken().isBlank()) {
            throw new RepositoryConnectionException(RepositoryConnectionError.UNAUTHENTICATED);
        }
        if (command.getRepositoryConnectionId() == null) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }

        UUID tenantId = authority.tenant(command.getActor(), command.getCorrelationId());
        if (tenantId == null) {
            throw new RepositoryConnectionException(RepositoryConnectionError.FORBIDDEN_SCOPE);
        }

        var scope = store.findScope(tenantId, command.getRepositoryConnectionId())
                .orElseThrow(() -> new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_NOT_FOUND));

        var authorization = authority.authorize(
                command.getActor(), scope.workspaceId(), command.getCorrelationId());
        if (!tenantId.equals(authorization.getTenantId())) {
            throw new RepositoryConnectionException(RepositoryConnectionError.FORBIDDEN_SCOPE);
        }

        return store.disconnect(
                tenantId,
                scope.workspaceId(),
                command.getRepositoryConnectionId(),
                authorization.getActorIdentityId(),
                command.getReason(),
                command.getCorrelationId());
    }
}
