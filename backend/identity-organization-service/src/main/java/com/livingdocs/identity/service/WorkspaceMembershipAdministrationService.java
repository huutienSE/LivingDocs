package com.livingdocs.identity.service;

import com.livingdocs.identity.dto.response.WorkspaceMembershipResponse;
import java.util.List;
import java.util.UUID;

public interface WorkspaceMembershipAdministrationService {
    List<WorkspaceMembershipResponse> list(UUID actor, UUID tenantId, UUID workspaceId);
    WorkspaceMembershipResponse add(UUID actor, UUID tenantId, UUID workspaceId, UUID tenantMembershipId);
    void revoke(UUID actor, UUID tenantId, UUID workspaceId, UUID workspaceMembershipId);
    WorkspaceMembershipResponse replaceRoles(UUID actor, UUID tenantId, UUID workspaceId,
                                             UUID workspaceMembershipId, long expectedVersion,
                                             List<String> roleCodes);
    List<String> roleCatalog(UUID actor, UUID tenantId, UUID workspaceId);
}
