package com.livingdocs.identity.service;

import com.livingdocs.identity.dto.response.TenantInvitationResponse;
import java.util.List;
import java.util.UUID;

public interface TenantInvitationService {
    void invite(UUID actor, UUID tenantId, String email);
    List<TenantInvitationResponse> listOwn(UUID actor);
    UUID accept(UUID actor, UUID invitationId);
    void cancel(UUID actor, UUID tenantId, String email);
}
