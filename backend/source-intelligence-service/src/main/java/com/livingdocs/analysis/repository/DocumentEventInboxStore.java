package com.livingdocs.analysis.repository;

import com.livingdocs.analysis.kafka.DocumentPublishedEventDecoder.Event;
import com.livingdocs.analysis.kafka.DocumentPublishedEventDecoder.Rejected;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class DocumentEventInboxStore {
	private final JdbcTemplate jdbc;

	public enum Decision { NEW, DUPLICATE, OUT_OF_ORDER }

	public Decision inspect(Event event, String hash) {
		var hashes = jdbc.queryForList("""
				SELECT payload_sha256 FROM intelligence.document_event_inbox
				WHERE tenant_id = ? AND event_id = ?
				""", String.class, event.tenantId(), event.eventId());
		if (!hashes.isEmpty()) {
			if (!hash.equals(hashes.getFirst())) throw new Rejected("EVENT_ID_CONFLICT");
			return Decision.DUPLICATE;
		}
		boolean older = Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM intelligence.document_event_inbox
					WHERE tenant_id = ? AND document_id = ? AND aggregate_revision >= ?)
				""", Boolean.class, event.tenantId(), event.documentId(), event.aggregateRevision()));
		return older ? Decision.OUT_OF_ORDER : Decision.NEW;
	}

	public void lockDocument(Event event) {
		// Serialize even the first publication. No lock is held during the remote validation.
		jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
				Object.class, event.tenantId() + ":" + event.documentId());
	}

	public boolean insert(Event event, String hash, String outcome) {
		return jdbc.update("""
				INSERT INTO intelligence.document_event_inbox
					(tenant_id, event_id, workspace_id, repository_connection_id, document_id, document_version_id,
					 aggregate_revision, bound_source_sha, correlation_id, payload_sha256, status, resolution_outcome)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
				ON CONFLICT (tenant_id, event_id) DO NOTHING
				""", event.tenantId(), event.eventId(), event.workspaceId(), event.repositoryConnectionId(),
				event.documentId(), event.documentVersionId(), event.aggregateRevision(), event.boundSourceSha(),
				event.correlationId(), hash, "OUT_OF_ORDER".equals(outcome) ? "IGNORED" : "PROCESSED", outcome) == 1;
	}

	public void quarantine(String topic, int partition, long offset, String hash, String code) {
		jdbc.queryForObject("SELECT intelligence.quarantine_document_event(?, ?, ?, ?, ?)",
				Object.class, topic, partition, offset, hash, code);
	}
}
