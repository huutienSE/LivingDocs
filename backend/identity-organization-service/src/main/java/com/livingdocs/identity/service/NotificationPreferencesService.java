package com.livingdocs.identity.service;

import com.livingdocs.identity.dto.response.NotificationPreferencesResponse;
import java.util.UUID;

public interface NotificationPreferencesService {
    NotificationPreferencesResponse getPreferences(UUID identityId);

    NotificationPreferencesResponse patchPreferences(UUID identityId, String patchJson);
}
