package com.livingdocs.analysis.kafka;

import static com.livingdocs.analysis.kafka.C1RepositoryEventDecoder.sha256;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.livingdocs.analysis.adapter.S02TargetRefCodec;
import com.livingdocs.analysis.impact.ImpactClassifier.TargetKind;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.stereotype.Component;

@Component
public class DocumentPublishedEventDecoder {
	private final ObjectMapper json = new ObjectMapper()
			.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
			.disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
	private final JsonSchema schema;

	public DocumentPublishedEventDecoder() throws IOException {
		json.getFactory().setStreamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(12).build());
		try (var input = getClass().getResourceAsStream("/contracts/events/document-published.v1.schema.json")) {
			if (input == null) throw new IllegalStateException("DocumentPublished schema is missing");
			schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(json.readTree(input));
		}
	}

	public record Link(UUID sourceLinkId, String sourcePath, String symbol, String sectionRef) {}

	public record Event(UUID eventId, String schemaVersion, String eventType, String occurredAt, String correlationId,
			UUID tenantId, UUID workspaceId, UUID repositoryConnectionId, UUID documentId, UUID documentVersionId,
			int documentVersion, long aggregateRevision, String publishedAt, String boundSourceSha,
			TargetKind targetKind, String targetRef, List<Link> sourceLinks) {
		public Instant publicationTime() {
			return OffsetDateTime.parse(publishedAt).toInstant();
		}
	}

	public static class Rejected extends RuntimeException {
		public Rejected(String code) {
			super(code);
		}
	}

	public Event decode(ConsumerRecord<byte[], byte[]> record) {
		byte[] body = record.value();
		if (body == null || body.length == 0 || body.length > 1024 * 1024) throw new Rejected("SIZE");
		try {
			var root = json.readTree(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString());
			if (root == null || !schema.validate(root).isEmpty()) throw new Rejected("SCHEMA");
			var event = json.treeToValue(root, Event.class);
			OffsetDateTime.parse(event.occurredAt());
			event.publicationTime();
			S02TargetRefCodec.toS02Wire(event.targetKind(), event.targetRef());
			if (event.sourceLinks().stream().map(Link::sourceLinkId).distinct().count() != event.sourceLinks().size()
					|| event.sourceLinks().stream().anyMatch(link -> link.sourcePath().isBlank()
					|| (link.symbol() != null && link.symbol().isBlank())
					|| (link.sectionRef() != null && link.sectionRef().isBlank()))) throw new Rejected("SCHEMA");
			String key = "v1:" + sha256(json.writeValueAsBytes(List.of(event.tenantId(), event.workspaceId(),
					event.repositoryConnectionId(), event.documentId())));
			if (!Arrays.equals(record.key(), key.getBytes(StandardCharsets.UTF_8))) throw new Rejected("KEY");
			checkHeader(record, "eventId", event.eventId().toString());
			checkHeader(record, "correlationId", event.correlationId());
			checkHeader(record, "schemaVersion", event.schemaVersion());
			return event;
		} catch (IOException invalid) {
			throw new Rejected("ENCODING");
		} catch (IllegalArgumentException | DateTimeParseException invalid) {
			throw new Rejected("SCHEMA");
		}
	}

	private static void checkHeader(ConsumerRecord<byte[], byte[]> record, String name, String expected) {
		var headers = record.headers().headers(name).iterator();
		if (headers.hasNext() && (!Arrays.equals(headers.next().value(), expected.getBytes(StandardCharsets.UTF_8))
				|| headers.hasNext())) throw new Rejected("HEADERS");
	}
}
