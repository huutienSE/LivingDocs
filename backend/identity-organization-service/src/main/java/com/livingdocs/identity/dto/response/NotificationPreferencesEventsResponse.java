package com.livingdocs.identity.dto.response;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class NotificationPreferencesEventsResponse {
    private boolean driftDetected;
    private boolean reviewRequested;
    private boolean approvalDecided;
    private boolean invitationReceived;
}
