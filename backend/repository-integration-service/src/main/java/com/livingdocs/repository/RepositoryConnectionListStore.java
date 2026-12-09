package com.livingdocs.repository;

import com.livingdocs.model.RepositoryConnectionAccessLevel;
import com.livingdocs.model.RepositoryConnectionListResult;
import java.util.Set;
import java.util.UUID;

/** Read-only PostgreSQL store with RLS, exact COUNT(*), fixed sort, and query budget for API-048 (D03, D04, D06). */
public interface RepositoryConnectionListStore {
    RepositoryConnectionListResult findPage(
            UUID tenantId,
            UUID workspaceId,
            RepositoryConnectionAccessLevel accessLevel,
            Set<UUID> authorizedRepositoryIds,
            int page,
            int size);
}
