package com.livingdocs.analysis.kafka;

import static com.livingdocs.analysis.kafka.C1RepositoryEventDecoder.GROUP;
import static com.livingdocs.analysis.kafka.C1RepositoryEventDecoder.TOPIC;

import com.livingdocs.analysis.kafka.C1RepositoryEventDecoder.Rejected;
import com.livingdocs.analysis.service.RepositoryEventAdmissionService;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(name = "livingdocs.s03.consumer.enabled", havingValue = "true")
public class RepositorySourceEventListener {
    private final C1RepositoryEventDecoder decoder;
    private final RepositoryEventAdmissionService admission;
    private final MeterRegistry metrics;

    @KafkaListener(topics = TOPIC, groupId = GROUP)
    public void consume(ConsumerRecord<byte[], byte[]> record, Acknowledgment acknowledgment) {
        try {
            var event = decoder.decode(record);
            var result = admission.admit(event);
            String disposition = result.duplicate() ? "duplicate" : "accepted";
            metrics.counter("livingdocs.s03.inbox.records", "disposition", disposition).increment();
            log.info("S03 event {} eventId={} correlationId={} deliveryId={} jobId={} partition={} offset={}",
                    disposition, event.eventId(), event.correlationId(), event.deliveryId(), result.jobId(),
                    record.partition(), record.offset());
        } catch (Rejected rejected) {
            admission.quarantine(C1RepositoryEventDecoder.coordinates(record), C1RepositoryEventDecoder.sha256(record.value()),
                    rejected.getMessage(), rejected.correlationId());
            metrics.counter("livingdocs.s03.inbox.records", "disposition", "quarantined").increment();
            log.warn("S03 event quarantined code={} correlationId={} partition={} offset={}",
                    rejected.getMessage(), rejected.correlationId(), record.partition(), record.offset());
        }
        // Both service methods return after their own PostgreSQL transaction has committed.
        acknowledgment.acknowledge();
    }
}
