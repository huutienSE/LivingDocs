package com.livingdocs.analysis.repository;

import com.livingdocs.analysis.kafka.C1RepositoryEventDecoder.Coordinates;
import com.livingdocs.analysis.kafka.C1RepositoryEventDecoder.Event;
import com.livingdocs.analysis.kafka.C1RepositoryEventDecoder.Rejected;
import com.livingdocs.analysis.service.RepositoryEventAdmissionService.Admission;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class RepositoryEventInboxStore {
    private final JdbcTemplate jdbc;

    public Admission admit(Event event) {
        jdbc.execute("SET LOCAL statement_timeout = '10s'");
        jdbc.execute("SET LOCAL lock_timeout = '5s'");
        var existing = findEvent(event);
        if (existing != null) return reconcileEvent(event, existing);

        int jobsInserted = jdbc.update("""
                INSERT INTO intelligence.analysis_jobs (
                  tenant_id, workspace_id, repository_connection_id, external_job_key,
                  target_kind, target_ref, comparison_intent, comparison_before_sha,
                  authoritative_target_sha, declared_scope_completeness, status,
                  event_authority, worker_next_attempt_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'PARTIAL', 'QUEUED', ?::jsonb, clock_timestamp())
                ON CONFLICT (tenant_id, external_job_key) DO NOTHING
                """, event.tenantId(), event.workspaceId(), event.repositoryId(), event.occurrence(),
                event.targetKind(), event.targetRef(), event.baseSha() == null ? "INITIAL_ASSESSMENT" : "REVISION_COMPARISON",
                event.baseSha(), event.headSha(), event.authority());

        UUID job = jdbc.query("""
                SELECT job_id FROM intelligence.analysis_jobs
                WHERE tenant_id = ? AND external_job_key = ? AND event_authority = ?::jsonb
                """, rs -> rs.next() ? rs.getObject("job_id", UUID.class) : null,
                event.tenantId(), event.occurrence(), event.authority());
        Coordinates c = event.coordinates();
        int inserted = jdbc.update("""
                INSERT INTO intelligence.repository_event_inbox (
                  event_id, tenant_id, workspace_id, repository_connection_id, job_id,
                  correlation_id, delivery_id, semantic_fingerprint, logical_occurrence_key,
                  payload_hash, topic, partition_number, record_offset
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (event_id) DO NOTHING
                """, event.eventId(), event.tenantId(), event.workspaceId(), event.repositoryId(), job != null ? job : UUID.randomUUID(),
                event.correlationId(), event.deliveryId(), event.fingerprint(), event.occurrence(),
                event.payloadHash(), c.topic(), c.partition(), c.offset());
        // The unique index also sees other tenants. Only the scoped re-read can identify a replay.
        if (inserted == 0) return reconcileEvent(event, findEvent(event));
        if (job == null) throw new Rejected("OCCURRENCE_CONFLICT", event.correlationId());
        return new Admission(job, jobsInserted == 0);
    }

    public void quarantine(Coordinates coordinates, String hash, String reason, UUID correlation) {
        jdbc.query("""
                SELECT intelligence.quarantine_repository_event(?, ?, ?, ?, ?, ?)
                """, rs -> {}, coordinates.topic(), coordinates.partition(), coordinates.offset(), hash, reason, correlation);
    }

    private Receipt findEvent(Event event) {
        return jdbc.query("""
                SELECT payload_hash, job_id FROM intelligence.repository_event_inbox WHERE tenant_id = ? AND event_id = ?
                """, rs -> rs.next() ? new Receipt(rs.getString("payload_hash"), rs.getObject("job_id", UUID.class)) : null,
                event.tenantId(), event.eventId());
    }

    private Admission reconcileEvent(Event event, Receipt existing) {
        if (existing != null && event.payloadHash().equals(existing.hash())) {
            return new Admission(existing.jobId(), true);
        }
        throw new Rejected("EVENT_ID_CONFLICT", event.correlationId());
    }

    private record Receipt(String hash, UUID jobId) {}
}
