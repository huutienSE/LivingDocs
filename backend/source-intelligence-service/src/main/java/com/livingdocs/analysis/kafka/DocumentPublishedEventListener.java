package com.livingdocs.analysis.kafka;

import com.livingdocs.analysis.kafka.DocumentPublishedEventDecoder.Rejected;
import com.livingdocs.analysis.service.DocumentPublishedReconcilerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "livingdocs.s03.consumer.enabled", havingValue = "true")
public class DocumentPublishedEventListener {
	private final DocumentPublishedEventDecoder decoder;
	private final DocumentPublishedReconcilerService reconciler;

	@KafkaListener(topics = "${livingdocs.s03.document-consumer.topic:livingdocs.document.events.v1}",
			groupId = "${livingdocs.s03.document-consumer.group-id:livingdocs.s03.document-events.v1}")
	public void consume(ConsumerRecord<byte[], byte[]> record, Acknowledgment acknowledgment) {
		String hash = C1RepositoryEventDecoder.sha256(record.value());
		try {
			var event = decoder.decode(record);
			var outcome = reconciler.reconcile(event, hash);
			log.info("DocumentPublished eventId={} correlationId={} outcome={} partition={} offset={}",
					event.eventId(), event.correlationId(), outcome, record.partition(), record.offset());
		} catch (Rejected invalid) {
			reconciler.quarantine(record.topic(), record.partition(), record.offset(), hash, invalid.getMessage());
			log.warn("DocumentPublished quarantined code={} partition={} offset={}",
					invalid.getMessage(), record.partition(), record.offset());
		}
		// Infrastructure failures escape to the container for redelivery without committing the offset.
		acknowledgment.acknowledge();
	}
}
