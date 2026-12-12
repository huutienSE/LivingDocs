package com.livingdocs.service;

import com.livingdocs.model.RepositoryReauthorizeCommand;
import com.livingdocs.model.RepositoryReauthorizeResult;

/** Orchestrates API-051 controlled repository connection reauthorization with GitHub. */
public interface RepositoryReauthorizationService {
    RepositoryReauthorizeResult reauthorize(RepositoryReauthorizeCommand command);
}
