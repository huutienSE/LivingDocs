package com.livingdocs.service;

import com.livingdocs.model.RepositoryDisconnectCommand;
import com.livingdocs.model.RepositoryDisconnectResult;

/** Use case port for API-050 controlled repository disconnection. */
public interface RepositoryDisconnectionService {
    RepositoryDisconnectResult disconnect(RepositoryDisconnectCommand command);
}
