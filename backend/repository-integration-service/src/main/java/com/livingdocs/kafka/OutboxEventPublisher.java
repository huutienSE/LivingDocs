package com.livingdocs.kafka;

import java.util.Objects;
import java.util.UUID;

/** Publishes immutable C1 outbox records to Kafka and classifies broker failures. */
public interface OutboxEventPublisher {
    PublishReceipt publish(OutboxRecord record);

    record OutboxRecord(
            UUID outboxId,
            UUID eventId,
            UUID tenantId,
            UUID correlationId,
            int schemaVersion,
            String topic,
            String partitionKey,
            String payloadJson,
            int attemptCount,
            int maxAttempts,
            UUID leaseToken) {
        public OutboxRecord {
            Objects.requireNonNull(outboxId, "outboxId required");
            Objects.requireNonNull(eventId, "eventId required");
            Objects.requireNonNull(tenantId, "tenantId required");
            Objects.requireNonNull(correlationId, "correlationId required");
            Objects.requireNonNull(leaseToken, "leaseToken required");
        }
    }

    record PublishReceipt(int partition, long offset) {}

    final class OutboxPublishException extends RuntimeException {
        private final boolean retryable;
        private final String errorCode;

        public OutboxPublishException(boolean retryable, String errorCode, String safeMessage, Throwable cause) {
            super(safeMessage, cause);
            this.retryable = retryable;
            this.errorCode = errorCode == null ? "KAFKA_PUBLISH_FAILED" : errorCode;
        }

        public boolean isRetryable() {
            return retryable;
        }

        public String getErrorCode() {
            return errorCode;
        }
    }
}
