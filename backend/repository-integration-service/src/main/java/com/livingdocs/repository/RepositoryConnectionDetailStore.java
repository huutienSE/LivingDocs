package com.livingdocs.repository;

import com.livingdocs.model.RepositoryConnectionDetailRecord;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped read-only store for API-049 repository connection details. */
public interface RepositoryConnectionDetailStore {
    Optional<RepositoryConnectionDetailRecord> findById(UUID tenantId, UUID repositoryConnectionId);
}
