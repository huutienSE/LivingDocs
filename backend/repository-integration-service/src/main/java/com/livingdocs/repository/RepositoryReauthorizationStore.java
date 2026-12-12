package com.livingdocs.repository;

import com.livingdocs.model.RepositoryReauthorizeResult;
import com.livingdocs.model.VerifiedRepositoryEvidence;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped atomic store for API-051 repository connection reauthorization. */
public interface RepositoryReauthorizationStore {

    record ReauthorizationTarget(UUID workspaceId, String externalRepoId, String status) {}

    Optional<ReauthorizationTarget> findTarget(UUID tenantId, UUID repositoryConnectionId);

    RepositoryReauthorizeResult reauthorize(
            UUID tenantId,
            UUID workspaceId,
            UUID repositoryConnectionId,
            UUID actorIdentityId,
            VerifiedRepositoryEvidence evidence,
            String correlationId);
}
