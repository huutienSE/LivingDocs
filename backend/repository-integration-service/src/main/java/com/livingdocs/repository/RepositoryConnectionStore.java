package com.livingdocs.repository;

import com.livingdocs.model.RepositoryConnectResult;
import com.livingdocs.model.VerifiedRepositoryEvidence;
import java.util.UUID;

/** Atomic, race-safe persistence and append-only audit port for verified repository connections. */
public interface RepositoryConnectionStore {
    RepositoryConnectResult persistVerifiedConnection(UUID tenantId, UUID workspaceId, UUID actorIdentityId,
                                                      VerifiedRepositoryEvidence evidence, String correlationId);
}
