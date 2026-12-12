package com.livingdocs.identity.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.livingdocs.identity.dto.request.NotificationPreferencesPatchRequest;
import com.livingdocs.identity.dto.response.NotificationPreferencesEventsResponse;
import com.livingdocs.identity.dto.response.NotificationPreferencesResponse;
import com.livingdocs.identity.repository.NotificationPreferencesRepository;
import com.livingdocs.identity.security.TenantContext;
import com.livingdocs.identity.service.NotificationPreferencesService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class NotificationPreferencesServiceImpl implements NotificationPreferencesService {
    private static final ObjectMapper JSON = new ObjectMapper();

    private final TenantContext context;
    private final NotificationPreferencesRepository preferences;

    @Override
    public NotificationPreferencesResponse getPreferences(UUID identityId) {
        return context.readForIdentity(identityId, () -> preferences.find(identityId)
                .orElseGet(NotificationPreferencesServiceImpl::defaults));
    }

    @Override
    public NotificationPreferencesResponse patchPreferences(UUID identityId, String patchJson) {
        JsonNode body;
        try {
            body = JSON.readTree(patchJson);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("Invalid notification preferences patch", ex);
        }
        NotificationPreferencesPatchRequest patch = NotificationPreferencesPatchRequest.parse(body);
        // The repository merges presence flags inside one ON CONFLICT statement, so concurrent patches retain omissions.
        return context.writeForIdentity(identityId, () -> preferences.upsert(identityId, patch));
    }

    private static NotificationPreferencesResponse defaults() {
        return new NotificationPreferencesResponse(true, true, "IMMEDIATE",
                new NotificationPreferencesEventsResponse(true, true, true, true));
    }
}
