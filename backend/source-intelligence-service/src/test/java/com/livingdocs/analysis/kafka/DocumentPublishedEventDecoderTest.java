package com.livingdocs.analysis.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.livingdocs.analysis.kafka.DocumentPublishedEventDecoder.Rejected;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;

class DocumentPublishedEventDecoderTest {
	private static final String KEY = "v1:41fd896b5726e077f65e77ff58cde1547983e9e0bc944d215bb45deac76a1500";
	private final DocumentPublishedEventDecoder decoder;
	private final String fixture;

	DocumentPublishedEventDecoderTest() throws IOException {
		decoder = new DocumentPublishedEventDecoder();
		fixture = Files.readString(Path.of("../../contracts/events/fixtures/document-published/valid.json"));
	}

	@Test
	void acceptsCanonicalKeyAndRejectsMismatchedHeadersAndWrongKeys() {
		var record = record(KEY, fixture);
		var event = decoder.decode(record);
		assertThat(event.targetRef()).isEqualTo("refs/pull/42/head");
		assertThat(event.aggregateRevision()).isEqualTo(8);
		record.headers().add("eventId", "foreign".getBytes(StandardCharsets.UTF_8));
		assertThatThrownBy(() -> decoder.decode(record)).isInstanceOf(Rejected.class).hasMessage("HEADERS");
		assertThatThrownBy(() -> decoder.decode(record("wrong", fixture))).isInstanceOf(Rejected.class).hasMessage("KEY");
	}

	@Test
	void rejectsNonPublicationAmbiguousJsonAndInvalidTime() {
		for (String invalid : new String[] {
				fixture.replace("DOCUMENT_PUBLISHED", "DOCUMENT_APPROVED"),
				fixture.replace("refs/pull/42/head", "42"),
				fixture.replace("src/Order.java", "../Order.java"),
				fixture.replace("2026-12-12T05:00:00Z", "invalid"),
				fixture.replaceFirst("\\{", "{\\\"aggregateRevision\\\":1,"),
				fixture + "{}"}) {
			assertThatThrownBy(() -> decoder.decode(record(KEY, invalid))).isInstanceOf(Rejected.class);
		}
	}

	private ConsumerRecord<byte[], byte[]> record(String key, String body) {
		return new ConsumerRecord<>("livingdocs.document.events.v1", 0, 0,
				key.getBytes(StandardCharsets.UTF_8), body.getBytes(StandardCharsets.UTF_8));
	}
}
