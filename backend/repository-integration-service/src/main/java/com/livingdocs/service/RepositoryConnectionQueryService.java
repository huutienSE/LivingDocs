package com.livingdocs.service;

import com.livingdocs.model.RepositoryConnectionDetailQuery;
import com.livingdocs.model.RepositoryConnectionDetailResult;
import com.livingdocs.model.RepositoryConnectionListQuery;
import com.livingdocs.model.RepositoryConnectionListResult;

/** Orchestrates API-048 listing and API-049 connection detail read authorization under PostgreSQL RLS. */
public interface RepositoryConnectionQueryService {
    RepositoryConnectionListResult list(RepositoryConnectionListQuery query);

    RepositoryConnectionDetailResult getDetail(RepositoryConnectionDetailQuery query);
}
