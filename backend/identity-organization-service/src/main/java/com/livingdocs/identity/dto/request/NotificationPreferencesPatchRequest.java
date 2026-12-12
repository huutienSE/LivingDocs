package com.livingdocs.identity.dto.request;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Iterator;
import java.util.Set;
import lombok.Getter;

/** A validated partial update that retains whether each JSON field was supplied. */
@Getter
public final class NotificationPreferencesPatchRequest {
    private static final Set<String> TOP_LEVEL_FIELDS = Set.of(
            "inAppEnabled", "emailEnabled", "digestFrequency", "events");
    private static final Set<String> EVENT_FIELDS = Set.of(
            "driftDetected", "reviewRequested", "approvalDecided", "invitationReceived");
    private static final Set<String> DIGEST_FREQUENCIES = Set.of("IMMEDIATE", "DAILY", "WEEKLY", "NONE");

    private final boolean inAppEnabledProvided;
    private final boolean inAppEnabled;
    private final boolean emailEnabledProvided;
    private final boolean emailEnabled;
    private final boolean digestFrequencyProvided;
    private final String digestFrequency;
    private final boolean driftDetectedProvided;
    private final boolean driftDetected;
    private final boolean reviewRequestedProvided;
    private final boolean reviewRequested;
    private final boolean approvalDecidedProvided;
    private final boolean approvalDecided;
    private final boolean invitationReceivedProvided;
    private final boolean invitationReceived;

    private NotificationPreferencesPatchRequest(
            boolean inAppEnabledProvided, boolean inAppEnabled,
            boolean emailEnabledProvided, boolean emailEnabled,
            boolean digestFrequencyProvided, String digestFrequency,
            boolean driftDetectedProvided, boolean driftDetected,
            boolean reviewRequestedProvided, boolean reviewRequested,
            boolean approvalDecidedProvided, boolean approvalDecided,
            boolean invitationReceivedProvided, boolean invitationReceived) {
        this.inAppEnabledProvided = inAppEnabledProvided;
        this.inAppEnabled = inAppEnabled;
        this.emailEnabledProvided = emailEnabledProvided;
        this.emailEnabled = emailEnabled;
        this.digestFrequencyProvided = digestFrequencyProvided;
        this.digestFrequency = digestFrequency;
        this.driftDetectedProvided = driftDetectedProvided;
        this.driftDetected = driftDetected;
        this.reviewRequestedProvided = reviewRequestedProvided;
        this.reviewRequested = reviewRequested;
        this.approvalDecidedProvided = approvalDecidedProvided;
        this.approvalDecided = approvalDecided;
        this.invitationReceivedProvided = invitationReceivedProvided;
        this.invitationReceived = invitationReceived;
    }

    public static NotificationPreferencesPatchRequest parse(JsonNode body) {
        if (body == null || !body.isObject() || body.isEmpty()) throw invalid();
        rejectUnknown(body, TOP_LEVEL_FIELDS);

        boolean inAppProvided = body.has("inAppEnabled");
        boolean inApp = inAppProvided && booleanValue(body.get("inAppEnabled"));
        boolean emailProvided = body.has("emailEnabled");
        boolean email = emailProvided && booleanValue(body.get("emailEnabled"));
        boolean digestProvided = body.has("digestFrequency");
        String digest = null;
        if (digestProvided) {
            JsonNode value = body.get("digestFrequency");
            if (value == null || !value.isTextual() || !DIGEST_FREQUENCIES.contains(value.textValue())) {
                throw invalid();
            }
            digest = value.textValue();
        }

        JsonNode events = body.get("events");
        if (body.has("events") && (events == null || !events.isObject() || events.isEmpty())) throw invalid();
        if (events != null) rejectUnknown(events, EVENT_FIELDS);

        boolean driftProvided = events != null && events.has("driftDetected");
        boolean drift = driftProvided && booleanValue(events.get("driftDetected"));
        boolean reviewProvided = events != null && events.has("reviewRequested");
        boolean review = reviewProvided && booleanValue(events.get("reviewRequested"));
        boolean approvalProvided = events != null && events.has("approvalDecided");
        boolean approval = approvalProvided && booleanValue(events.get("approvalDecided"));
        boolean invitationProvided = events != null && events.has("invitationReceived");
        boolean invitation = invitationProvided && booleanValue(events.get("invitationReceived"));

        return new NotificationPreferencesPatchRequest(inAppProvided, inApp, emailProvided, email,
                digestProvided, digest, driftProvided, drift, reviewProvided, review,
                approvalProvided, approval, invitationProvided, invitation);
    }

    private static void rejectUnknown(JsonNode object, Set<String> allowed) {
        Iterator<String> fields = object.fieldNames();
        while (fields.hasNext()) {
            if (!allowed.contains(fields.next())) throw invalid();
        }
    }

    private static boolean booleanValue(JsonNode value) {
        if (value == null || !value.isBoolean()) throw invalid();
        return value.booleanValue();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid notification preferences patch");
    }
}
