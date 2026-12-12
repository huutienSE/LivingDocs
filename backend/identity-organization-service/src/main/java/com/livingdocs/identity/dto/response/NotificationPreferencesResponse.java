package com.livingdocs.identity.dto.response;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class NotificationPreferencesResponse {
    private boolean inAppEnabled;
    private boolean emailEnabled;
    private String digestFrequency;
    private NotificationPreferencesEventsResponse events;
}
