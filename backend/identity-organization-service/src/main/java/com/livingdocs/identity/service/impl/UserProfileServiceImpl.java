package com.livingdocs.identity.service.impl;

import com.livingdocs.identity.dto.response.UserProfileResponse;
import com.livingdocs.identity.entity.Identity;
import com.livingdocs.identity.exception.AuthorityException;
import com.livingdocs.identity.repository.IdentityRepository;
import com.livingdocs.identity.repository.UserProfileRepository;
import com.livingdocs.identity.security.TenantContext;
import com.livingdocs.identity.service.UserProfileService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class UserProfileServiceImpl implements UserProfileService {
    private final TenantContext context;
    private final IdentityRepository identities;
    private final UserProfileRepository profiles;

    @Override
    public UserProfileResponse getProfile(UUID identityId) {
        return context.readForIdentity(identityId, () -> {
            Identity identity = identities.findById(identityId)
                    .orElseThrow(() -> new AuthorityException("IDENTITY_INACTIVE"));
            String displayName = profiles.findDisplayName(identityId).orElse(null);
            // Reuses the verified identity scope; null means onboarding without an active Tenant membership.
            UUID activeTenantId = context.currentTenant(identityId);
            return new UserProfileResponse(identity.getIdentityId(), identity.getEmail(),
                    displayName, activeTenantId);
        });
    }

    @Override
    public UserProfileResponse updateDisplayName(UUID identityId, String displayName) {
        String normalized = displayName == null ? "" : displayName.trim();
        if (normalized.isEmpty() || normalized.length() > 120) {
            throw new IllegalArgumentException("displayName must contain 1 to 120 characters after trimming");
        }
        // TenantContext sets app.identity_id and checks ACTIVE in the same transaction as this RLS-protected upsert.
        context.writeForIdentity(identityId, () -> profiles.upsertDisplayName(identityId, normalized));
        return getProfile(identityId);
    }
}
