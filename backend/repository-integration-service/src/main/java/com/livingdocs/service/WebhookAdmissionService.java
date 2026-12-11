package com.livingdocs.service;

import com.livingdocs.webhook.PreparedWebhook;
import java.util.Objects;
import java.util.UUID;

/** Atomically admits verified webhook proposals into S02 observation, receipt, occurrence and outbox tables. */
public interface WebhookAdmissionService {
    AdmissionResult admit(PreparedWebhook prepared, UUID correlationId);

    enum Outcome {
        ACCEPTED,
        DUPLICATE,
        IGNORED
    }

    record AdmissionResult(Outcome outcome, int acceptedCount) {
        public AdmissionResult {
            Objects.requireNonNull(outcome, "outcome required");
            if (acceptedCount < 0) {
                throw new IllegalArgumentException("acceptedCount must be non-negative");
            }
        }
    }
}
