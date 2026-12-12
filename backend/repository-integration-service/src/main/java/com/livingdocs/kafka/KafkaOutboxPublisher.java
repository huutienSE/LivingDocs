package com.livingdocs.kafka;

import com.livingdocs.config.OutboxRelayProperties;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.errors.InvalidTopicException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.SerializationException;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/** Publishes immutable C1 outbox events to Kafka with C1 envelope headers and bounded send timeout. */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "livingdocs.outbox.enabled", havingValue = "true")
public class KafkaOutboxPublisher implements OutboxEventPublisher {
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final OutboxRelayProperties properties;

    @Override
    public PublishReceipt publish(OutboxRecord record) {
        Objects.requireNonNull(record, "record required");
        ProducerRecord<String, String> producerRecord = new ProducerRecord<>(
                record.topic(),
                null,
                record.partitionKey(),
                record.payloadJson());
        producerRecord.headers()
                .add(new RecordHeader("eventId", record.eventId().toString().getBytes(StandardCharsets.UTF_8)))
                .add(new RecordHeader("correlationId", record.correlationId().toString().getBytes(StandardCharsets.UTF_8)))
                .add(new RecordHeader("schemaVersion",
                        Integer.toString(record.schemaVersion()).getBytes(StandardCharsets.UTF_8)));

        try {
            var sendResult = kafkaTemplate.send(producerRecord)
                    .get(properties.getSendTimeout().toMillis(), TimeUnit.MILLISECONDS);
            RecordMetadata metadata = sendResult.getRecordMetadata();
            return new PublishReceipt(metadata.partition(), metadata.offset());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new OutboxPublishException(true, "KAFKA_INTERRUPTED", "Kafka publish interrupted", ex);
        } catch (TimeoutException ex) {
            throw new OutboxPublishException(true, "KAFKA_TIMEOUT", "Kafka broker ACK timed out", ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
            boolean nonRetryable = cause instanceof SerializationException
                    || cause instanceof InvalidTopicException
                    || cause instanceof RecordTooLargeException;
            String code = nonRetryable ? "KAFKA_NON_RETRYABLE" : "KAFKA_BROKER_UNAVAILABLE";
            throw new OutboxPublishException(!nonRetryable, code, sanitizeMessage(cause), cause);
        } catch (RuntimeException ex) {
            throw new OutboxPublishException(true, "KAFKA_SEND_FAILED", sanitizeMessage(ex), ex);
        }
    }

    private static String sanitizeMessage(Throwable cause) {
        String raw = cause.getClass().getSimpleName()
                + (cause.getMessage() == null ? "" : ": " + cause.getMessage());
        return raw.length() <= 500 ? raw : raw.substring(0, 500);
    }
}
