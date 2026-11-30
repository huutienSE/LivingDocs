package com.livingdocs.identity.service;

import com.livingdocs.identity.dto.response.WorkspacePageResponse;
import com.livingdocs.identity.dto.response.WorkspaceResponse;
import java.util.UUID;

public interface WorkspaceAdministrationService {
    record Created(WorkspaceResponse workspace, boolean firstApplication) {}
    WorkspacePageResponse list(UUID actor, UUID tenantId, int page, int size);
    Created create(UUID actor, UUID tenantId, UUID key, String name);
}
