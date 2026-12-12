package com.livingdocs.identity.service;

import com.livingdocs.identity.dto.response.UserProfileResponse;
import java.util.UUID;

public interface UserProfileService {
    UserProfileResponse getProfile(UUID identityId);

    UserProfileResponse updateDisplayName(UUID identityId, String displayName);
}
