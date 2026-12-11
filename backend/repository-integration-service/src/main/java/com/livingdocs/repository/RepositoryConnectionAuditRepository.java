package com.livingdocs.repository;

import com.livingdocs.entity.RepositoryConnectionAuditEntity;
import java.util.List;
import java.util.UUID;

/** Append-only repository connection audit store. */
public interface RepositoryConnectionAuditRepository extends ScopedRepository<RepositoryConnectionAuditEntity> {

    List<RepositoryConnectionAuditEntity> findByTenantIdAndWorkspaceIdAndRepositoryConnectionIdOrderByOccurredAtAsc(
            UUID tenantId, UUID workspaceId, UUID repositoryConnectionId);
}
