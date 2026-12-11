package com.livingdocs.service;

import com.livingdocs.model.RepositoryConnectionListQuery;
import com.livingdocs.model.RepositoryConnectionListResult;

/** Orchestrates API-048 read authorization and bounded PostgreSQL listing. */
public interface RepositoryConnectionQueryService {
    RepositoryConnectionListResult list(RepositoryConnectionListQuery query);
}
