package com.livingdocs.document.kafka;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.livingdocs.document.exception.SourceEvidenceInsufficientException;
import com.livingdocs.document.model.CanonicalSourceTarget;
import com.livingdocs.document.model.DocumentVersion;
import com.livingdocs.document.repository.DocumentOutboxStore;
import com.livingdocs.document.repository.DocumentSourceLinkRepository;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class DocumentPublishedOutbox {
    private static final String SCHEMA_VERSION = "1.0";
    private final DocumentOutboxStore store;
    private final DocumentSourceLinkRepository links;
    private final String topic;
    private final ObjectMapper json = new ObjectMapper();
    private final JsonSchema schema;

    public DocumentPublishedOutbox(DocumentOutboxStore store, DocumentSourceLinkRepository links,
            @Value("${livingdocs.outbox.topic}") String topic) throws IOException {
        this.store = store;
        this.links = links;
        this.topic = topic;
        try (var input = getClass().getResourceAsStream("/contracts/events/document-published.v1.schema.json")) {
            if (input == null) throw new IllegalStateException("DocumentPublished schema is missing");
            schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(json.readTree(input));
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(DocumentVersion version, Instant publishedAt, String correlation) {
        var publication = store.nextPublication(version);
        var target = CanonicalSourceTarget.from(version);
        var eventId = UUID.randomUUID();
        var payload = json.createObjectNode()
                .put("eventId", eventId.toString()).put("schemaVersion", SCHEMA_VERSION)
                .put("eventType", "DOCUMENT_PUBLISHED").put("correlationId", correlation)
                .put("occurredAt", publishedAt.toString()).put("publishedAt", publishedAt.toString())
                .put("tenantId", version.tenantId().toString()).put("workspaceId", version.workspaceId().toString())
                .put("repositoryConnectionId", version.repositoryConnectionId().toString())
                .put("documentId", version.documentId().toString()).put("documentVersionId", version.id().toString())
                .put("documentVersion", publication.versionNo()).put("aggregateRevision", publication.aggregateRevision())
                .put("boundSourceSha", version.sourceSha().toLowerCase(Locale.ROOT))
                .put("targetKind", target.kind()).put("targetRef", target.ref());
        payload.set("sourceLinks", json.valueToTree(links.byVersion(version)));
        if (!schema.validate(payload).isEmpty()) throw new SourceEvidenceInsufficientException();
        try {
            byte[] scope = json.writeValueAsBytes(List.of(version.tenantId(), version.workspaceId(),
                    version.repositoryConnectionId(), version.documentId()));
            String key = "v1:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(scope));
            store.enqueue(version, publication.aggregateRevision(), eventId, correlation, SCHEMA_VERSION, topic,
                    key, json.writeValueAsString(payload));
        } catch (IOException | NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Cannot encode DocumentPublished", failure);
        }
    }
}
