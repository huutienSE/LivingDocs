package com.livingdocs.identity.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.livingdocs.identity.dto.response.NotificationPreferencesResponse;
import java.util.UUID;

public interface NotificationPreferencesService {
    NotificationPreferencesResponse getPreferences(UUID identityId);

    NotificationPreferencesResponse patchPreferences(UUID identityId, JsonNode patch);
}
