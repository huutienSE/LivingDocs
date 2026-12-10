package com.livingdocs.identity.service;

import com.livingdocs.identity.model.ExternalPrincipal;

import java.util.UUID;

public interface ExternalIdentityService {
    UUID login(ExternalPrincipal principal);

    void link(UUID actor, ExternalPrincipal principal);

    boolean owns(UUID actor, ExternalPrincipal principal);
}
