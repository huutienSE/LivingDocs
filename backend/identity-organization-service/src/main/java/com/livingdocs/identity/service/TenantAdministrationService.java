package com.livingdocs.identity.service;

import com.livingdocs.identity.dto.response.TenantMembershipResponse;
import java.util.List;
import java.util.UUID;

public interface TenantAdministrationService {
    List<TenantMembershipResponse> listMembers(UUID actor, UUID tenantId);
    void revokeMember(UUID actor, UUID tenantId, UUID membershipId);
}
