package com.livingdocs.analysis.kafka;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.stereotype.Component;

@Component
public class C1RepositoryEventDecoder {
    public static final String TOPIC = "livingdocs.repository.events.v1";
    public static final String GROUP = "livingdocs.s03.repository-events.v1";
    private static final int MAX_RECORD_BYTES = 64 * 1024;

    private final ObjectMapper json = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final JsonSchema schema;

    public C1RepositoryEventDecoder() {
        json.getFactory().setStreamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(20).build());
        try (var stream = getClass().getResourceAsStream("/contracts/events/repository-source-event.v1.schema.json")) {
            if (stream == null) throw new IllegalStateException("Canonical repository event schema is missing");
            schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(json.readTree(stream));
        } catch (IOException failure) {
            throw new IllegalStateException("Canonical repository event schema cannot be read", failure);
        }
    }

    public Event decode(ConsumerRecord<byte[], byte[]> record) {
        var coordinates = coordinates(record);
        var body = record.value();
        if (body == null || body.length == 0 || body.length > MAX_RECORD_BYTES) {
            throw new Rejected("C1_SIZE", null);
        }
        JsonNode root;
        try {
            String utf8 = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
            root = json.readTree(utf8);
        } catch (IOException failure) {
            throw new Rejected("C1_ENCODING", null);
        }
        if (root == null || !schema.validate(root).isEmpty()) throw new Rejected("C1_SCHEMA", null);
        UUID correlation = UUID.fromString(root.path("correlationId").asText());
        String eventId = root.path("eventId").asText();
        JsonNode scope = root.path("scope");
        JsonNode source = root.path("source");
        JsonNode comparison = source.path("comparison");
        String tenant = scope.path("tenantId").asText();
        String workspace = scope.path("workspaceId").asText();
        String repo = scope.path("repositoryConnectionId").asText();
        String kind = source.path("targetKind").asText();
        String ref = source.path("targetRef").asText();
        String mode = source.path("processingMode").asText();
        String comparisonKind = comparison.path("kind").asText();
        String base = comparison.has("baseSha") ? comparison.path("baseSha").asText() : null;
        String head = comparison.path("headSha").asText();
        verifyEncoding(root, scope, source, correlation);

        String partitionKey = "v1:" + hashArray(List.of(tenant, workspace, repo, kind, ref));
        if (!Arrays.equals(partitionKey.getBytes(StandardCharsets.UTF_8), record.key())) {
            throw new Rejected("C1_KEY", correlation);
        }
        if (!headerMatches(record, "eventId", eventId)
                || !headerMatches(record, "correlationId", correlation.toString())
                || !headerMatches(record, "schemaVersion", "1")) {
            throw new Rejected("C1_HEADERS", correlation);
        }

        var facts = new ArrayList<>(Arrays.asList(tenant, workspace, repo, mode, kind, ref,
                comparisonKind, base, head));
        String fingerprint = hashArray(facts);
        List<Object> occurrence = new ArrayList<>(facts);
        occurrence.add(source.path("targetGeneration").longValue());
        String authority = json.createObjectNode().setAll(java.util.Map.of("scope", scope, "source", source)).toString();
        return new Event(UUID.fromString(eventId), correlation, root.path("origin").path("deliveryId").asText(),
                UUID.fromString(tenant), UUID.fromString(workspace), UUID.fromString(repo), kind, ref, base, head,
                fingerprint, hashArray(occurrence), sha256(body), authority, coordinates);
    }

    private void verifyEncoding(JsonNode root, JsonNode scope, JsonNode source, UUID correlation) {
        try {
            OffsetDateTime.parse(root.path("occurredAt").asText());
        } catch (DateTimeParseException invalid) {
            throw new Rejected("C1_ENCODING", correlation);
        }
        if (!safeStrings(root) || !root.path("schemaVersion").isIntegralNumber()
                || !isLong(scope.path("bindingRevision")) || !isLong(scope.path("policyRevision"))
                || !isLong(source.path("targetGeneration"))) {
            throw new Rejected("C1_ENCODING", correlation);
        }
        if (source.has("pullRequest")) {
            JsonNode number = source.path("pullRequest").path("number");
            if (!isLong(number) || !number.canConvertToInt()
                    || !source.path("targetRef").asText().equals("refs/pull/" + number.asText() + "/head")) {
                throw new Rejected("C1_ENCODING", correlation);
            }
        }
    }

    private static boolean safeStrings(JsonNode node) {
        if (node.isTextual()) {
            return node.asText().codePoints().noneMatch(c -> Character.isISOControl(c)
                    || (c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE));
        }
        for (JsonNode child : node) {
            if (!safeStrings(child)) return false;
        }
        return true;
    }

    private static boolean isLong(JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToLong() && node.longValue() > 0;
    }

    private static boolean headerMatches(ConsumerRecord<byte[], byte[]> record, String name, String expected) {
        var headers = record.headers().headers(name).iterator();
        if (!headers.hasNext()) return false;
        Header header = headers.next();
        return !headers.hasNext() && Arrays.equals(expected.getBytes(StandardCharsets.UTF_8), header.value());
    }

    private String hashArray(List<?> fields) {
        try {
            return sha256(json.writeValueAsBytes(fields));
        } catch (IOException impossible) {
            throw new IllegalStateException("Cannot encode canonical C1 identity", impossible);
        }
    }

    public static String sha256(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(body == null ? new byte[0] : body));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static Coordinates coordinates(ConsumerRecord<byte[], byte[]> record) {
        return new Coordinates(record.topic(), record.partition(), record.offset());
    }

    public record Coordinates(String topic, int partition, long offset) {}

    public record Event(UUID eventId, UUID correlationId, String deliveryId, UUID tenantId, UUID workspaceId,
                        UUID repositoryId, String targetKind, String targetRef, String baseSha, String headSha,
                        String fingerprint, String occurrence, String payloadHash, String authority,
                        Coordinates coordinates) {}

    public static final class Rejected extends RuntimeException {
        private final UUID correlationId;

        public Rejected(String code, UUID correlationId) {
            super(code);
            this.correlationId = correlationId;
        }

        public UUID correlationId() {
            return correlationId;
        }
    }
}
