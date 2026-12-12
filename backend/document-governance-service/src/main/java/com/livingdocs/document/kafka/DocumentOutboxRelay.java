package com.livingdocs.document.kafka;

import com.livingdocs.document.repository.DocumentOutboxStore;
import com.livingdocs.document.repository.DocumentOutboxStore.Claimed;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Component
@EnableScheduling
@RequiredArgsConstructor
@ConditionalOnProperty(name = "livingdocs.outbox.enabled", havingValue = "true")
public class DocumentOutboxRelay {
    private final DocumentOutboxStore store;
    private final KafkaTemplate<String, String> kafka;
    private final String worker = "s04-" + UUID.randomUUID();

    @Scheduled(fixedDelayString = "${livingdocs.outbox.poll-delay-ms:1000}")
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void poll() {
        // Claim immediately before each send so slow sends cannot exhaust other rows' leases.
        for (int i = 0; i < 25; i++) {
            var event = store.claim(worker);
            if (event.isEmpty() || !publish(event.get())) return;
        }
    }

    private boolean publish(Claimed event) {
        var record = new ProducerRecord<>(event.topic(), event.key(), event.payload());
        record.headers().add("eventId", event.eventId().toString().getBytes(StandardCharsets.UTF_8))
                .add("correlationId", event.correlationId().getBytes(StandardCharsets.UTF_8))
                .add("schemaVersion", event.schemaVersion().getBytes(StandardCharsets.UTF_8));
        RecordMetadata ack;
        try {
            ack = kafka.send(record).get(12, TimeUnit.SECONDS).getRecordMetadata();
        } catch (Exception failure) {
            try {
                long delay = Math.min(300L, 1L << Math.min(9, event.attempts() - 1));
                String status = store.fail(event, Instant.now().plusSeconds(delay));
                log.warn("DocumentPublished send failed eventId={} status={}", event.eventId(), status);
            } finally {
                if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            }
            return false;
        }
        // After an ACK only lease recovery may retry the immutable event if completion fails.
        if (!store.complete(event, ack.partition(), ack.offset())) {
            log.warn("DocumentPublished lease expired eventId={}", event.eventId());
        }
        return true;
    }
}
