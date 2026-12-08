package com.livingdocs.service;

import com.livingdocs.model.RepositoryConnectCommand;
import com.livingdocs.model.RepositoryConnectResult;

/** Public service seam for API-047 repository connection orchestration. */
public interface RepositoryConnectionService {
    RepositoryConnectResult connect(RepositoryConnectCommand command);
}
