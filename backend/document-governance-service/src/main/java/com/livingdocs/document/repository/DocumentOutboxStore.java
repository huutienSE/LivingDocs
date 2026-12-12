package com.livingdocs.document.repository;

import com.livingdocs.document.model.DocumentVersion;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Publish uses the tenant-bound JPA transaction. Each relay call commits before returning to Kafka. */
@Repository
@RequiredArgsConstructor
public class DocumentOutboxStore {
    private final JdbcTemplate jdbc;

    public record Publication(long aggregateRevision, int versionNo) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public Publication nextPublication(DocumentVersion version) {
        return jdbc.queryForObject("""
                WITH next_revision AS (
                    INSERT INTO document.publication_revisions AS counters (tenant_id, document_id, aggregate_revision)
                    VALUES (?, ?, 1)
                    ON CONFLICT (tenant_id, document_id) DO UPDATE
                        SET aggregate_revision = counters.aggregate_revision + 1
                    RETURNING tenant_id, document_id, aggregate_revision
                )
                SELECT n.aggregate_revision, v.version_no
                FROM next_revision n JOIN document.document_versions v USING (tenant_id, document_id)
                WHERE v.document_version_id=? AND v.state='PUBLISHED'
                """, (row, index) -> new Publication(row.getLong(1), row.getInt(2)),
                version.tenantId(), version.documentId(), version.id());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(DocumentVersion version, long revision, UUID eventId, String correlation,
                        String schemaVersion, String topic, String key, String payload) {
        jdbc.update("""
                INSERT INTO document.outbox_events
                    (tenant_id, workspace_id, repository_connection_id, document_id, document_version_id,
                     aggregate_revision, event_id, correlation_id, schema_version, topic, partition_key, payload)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb))
                """, version.tenantId(), version.workspaceId(), version.repositoryConnectionId(), version.documentId(),
                version.id(), revision, eventId, correlation, schemaVersion, topic, key, payload);
    }

    public record Claimed(UUID id, UUID eventId, UUID lease, String correlationId, String schemaVersion,
                          String topic, String key, String payload, int attempts) {}

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<Claimed> claim(String worker) {
        return jdbc.query("SELECT * FROM document.claim_document_outbox_events(?, 1, 30)",
                (row, index) -> new Claimed(row.getObject("outbox_id", UUID.class), row.getObject("event_id", UUID.class),
                        row.getObject("lease_token", UUID.class), row.getString("correlation_id"),
                        row.getString("schema_version"), row.getString("topic"), row.getString("partition_key"),
                        row.getString("payload"), row.getInt("attempt_count")), worker).stream().findFirst();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean complete(Claimed event, int partition, long offset) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT document.complete_document_outbox_event(?, ?, ?, ?)",
                Boolean.class, event.id(), event.lease(), partition, offset));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public String fail(Claimed event, Instant retryAt) {
        return jdbc.queryForObject("""
                SELECT document.fail_document_outbox_event(?, ?, true, ?, 'KAFKA_SEND_FAILED', 'Kafka send failed')
                """, String.class, event.id(), event.lease(), Timestamp.from(retryAt));
    }
}
