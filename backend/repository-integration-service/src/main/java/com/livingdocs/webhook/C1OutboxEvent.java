package com.livingdocs.webhook;

import java.util.Objects;
import java.util.UUID;

/** Immutable C1 RepositorySourceChanged v1 envelope and outbox persistence payload. */
public record C1OutboxEvent(
        UUID eventId,
        UUID correlationId,
        String deliveryId,
        String eventType,
        int schemaVersion,
        String topic,
        String partitionKey,
        String semanticFingerprint,
        String logicalOccurrenceKey,
        String payloadJson) {

    public C1OutboxEvent {
        Objects.requireNonNull(eventId, "eventId required");
        Objects.requireNonNull(correlationId, "correlationId required");
        if (deliveryId == null || deliveryId.isBlank() || deliveryId.length() > 128) {
            throw new IllegalArgumentException("Invalid deliveryId");
        }
        if (!"RepositorySourceChanged".equals(eventType)) {
            throw new IllegalArgumentException("Invalid C1 eventType");
        }
        if (schemaVersion != 1) {
            throw new IllegalArgumentException("Unsupported C1 schemaVersion");
        }
        if (topic == null || topic.isBlank()) {
            throw new IllegalArgumentException("Topic required");
        }
        if (partitionKey == null || !partitionKey.startsWith("v1:")) {
            throw new IllegalArgumentException("Invalid C1 partitionKey");
        }
        if (semanticFingerprint == null || !semanticFingerprint.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid C1 semanticFingerprint");
        }
        if (logicalOccurrenceKey == null || !logicalOccurrenceKey.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid C1 logicalOccurrenceKey");
        }
        if (payloadJson == null || payloadJson.isBlank()) {
            throw new IllegalArgumentException("Payload JSON required");
        }
    }
}
