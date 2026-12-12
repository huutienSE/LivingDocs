package com.livingdocs.document.repository;

import com.livingdocs.document.entity.DocumentAuditEntity;
import com.livingdocs.document.exception.ReviewRevisionConflictException;
import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.DocumentVersion;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
@RequiredArgsConstructor
public class DocumentPublishRepository {
    private final EntityManager entities;
    private final DocumentVersionJpaRepository versions;
    private final DocumentAuditJpaRepository audits;

    public void boundLockWait() {
        entities.createNativeQuery("SELECT set_config('lock_timeout', '2000ms', true)", String.class)
                .getSingleResult();
    }

    public Optional<ApprovalProof> approval(DocumentVersion version) {
        var rows = entities.createNativeQuery("""
                WITH RECURSIVE proof(decision_id, approver_id, content_id, receipt, revision) AS (
                SELECT d.approval_decision_id, d.approver_identity_id,
                       a.metadata->>'contentRevisionId', a.metadata->'sourceValidation', d.resulting_revision
                FROM document.approval_decisions d
                JOIN document.document_audits a ON a.tenant_id=d.tenant_id
                  AND a.document_version_id=d.document_version_id AND a.workspace_id=:workspace
                  AND a.repository_connection_id=:repository AND a.action='MANAGER_FINAL_APPROVE'
                  AND a.actor_ref=cast(d.approver_identity_id as text)
                  AND a.metadata->>'decisionId'=cast(d.approval_decision_id as text)
                WHERE d.tenant_id=:tenant AND d.document_version_id=:version
                  AND d.decision='FINAL_APPROVE' AND d.resulting_state='APPROVED'
                  AND d.resulting_revision<=:revision
                  AND d.round_no=(SELECT max(current.round_no) FROM document.approval_decisions current
                      WHERE current.tenant_id=d.tenant_id AND current.document_version_id=d.document_version_id)
                  AND a.metadata->>'roundNo'=cast(d.round_no as text)
                  AND a.metadata->>'newRevision'=cast(d.resulting_revision as text)
                  AND a.metadata->'authorization'->>'action'='DOCUMENT_FINAL_APPROVE'
                  AND a.metadata->'authorization'->>'decisionId' IS NOT NULL
                  AND a.metadata->'authorization'->>'tenantId'=cast(d.tenant_id as text)
                  AND a.metadata->'authorization'->>'workspaceId'=cast(a.workspace_id as text)
                  AND a.metadata->'authorization'->>'repositoryConnectionId'=cast(a.repository_connection_id as text)
                UNION ALL
                -- Each extension must prove both consecutive transitions and the original approved content.
                SELECT p.decision_id, p.approver_id, p.content_id, r.source_receipt, r.resulting_revision
                FROM proof p
                JOIN document.revalidation_records r ON r.tenant_id=:tenant AND r.document_version_id=:version
                  AND r.prior_stage='APPROVED' AND r.prior_revision=p.revision+1
                  AND r.resulting_revision=p.revision+2 AND r.resulting_revision<=:revision
                  AND r.outcome='NO_RELEVANT_IMPACT' AND r.evidence_status='VERIFIED'
                  AND cast(r.content_revision_id as text)=p.content_id
                  AND lower(r.previous_source_sha)=lower(p.receipt->>'validatedHeadSha')
                  AND p.receipt->>'versionRevision'=cast(p.revision-1 as text)
                JOIN document.document_audits stale ON stale.document_audit_id=r.checkpoint_audit_id
                  AND stale.tenant_id=r.tenant_id AND stale.document_version_id=r.document_version_id
                  AND stale.workspace_id=:workspace AND stale.repository_connection_id=:repository
                  AND stale.action='PUBLISH_SOURCE_STALE' AND stale.previous_state='APPROVED'
                  AND stale.new_state='NEEDS_REVALIDATION' AND stale.source_sha=r.previous_source_sha
                  AND stale.metadata->>'priorCheckpoint'='APPROVED'
                  AND stale.metadata->>'approvalDecisionId'=cast(p.decision_id as text)
                  AND stale.metadata->>'contentRevisionId'=p.content_id
                  AND stale.metadata->>'previousRevision'=cast(p.revision as text)
                  AND stale.metadata->>'newRevision'=cast(r.prior_revision as text)
                  AND stale.metadata->>'targetKind'=r.source_receipt->>'targetKind'
                  AND stale.metadata->>'targetRef'=r.source_receipt->>'targetRef'
                  AND stale.metadata->>'configRevision'=r.source_receipt->>'configRevision'
                )
                SELECT decision_id, approver_id, content_id, cast(receipt as text) FROM proof WHERE revision=:revision
                """, Object[].class).setParameter("tenant", version.tenantId()).setParameter("version", version.id())
                .setParameter("workspace", version.workspaceId()).setParameter("repository", version.repositoryConnectionId())
                .setParameter("revision", version.revision()).getResultList();
        if (rows.size() != 1) return Optional.empty();
        Object[] row = (Object[]) rows.getFirst();
        return Optional.of(new ApprovalProof((UUID) row[0], (UUID) row[1], (String) row[2], (String) row[3]));
    }

    public record ApprovalProof(UUID decisionId, UUID approverId, String contentRevisionId, String sourceReceipt) {}

    public long transition(DocumentVersion before, DocumentState next, Instant publishedAt) {
        var row = versions.findById(before.id()).orElseThrow(ReviewRevisionConflictException::new);
        if (!row.getTenantId().equals(before.tenantId()) || row.getRevision() != before.revision()
                || row.getState() != DocumentState.APPROVED) {
            throw new ReviewRevisionConflictException();
        }
        row.recordPublishTransition(next, publishedAt);
        versions.flush();
        return row.getRevision();
    }

    public void audit(DocumentVersion before, DocumentState next, UUID actor, String action, Instant now,
                      String metadata) {
        audits.saveAndFlush(DocumentAuditEntity.builder().id(UUID.randomUUID()).tenantId(before.tenantId())
                .documentId(before.documentId()).versionId(before.id()).workspaceId(before.workspaceId())
                .repositoryConnectionId(before.repositoryConnectionId()).actorRef(actor.toString()).action(action)
                .previousState(before.state()).newState(next).sourceSha(before.sourceSha()).occurredAt(now)
                .metadataJson(metadata).build());
    }

    public void save(DocumentVersion version, UUID actor, String key, long expected, int status, String response) {
        entities.createNativeQuery("""
                INSERT INTO document.publish_receipts
                    (tenant_id, workspace_id, document_version_id, actor_id, idempotency_key,
                     expected_revision, result_status, response)
                VALUES (:tenant, :workspace, :version, :actor, :key, :expected, :status, cast(:response as jsonb))
                """).setParameter("tenant", version.tenantId()).setParameter("workspace", version.workspaceId())
                .setParameter("version", version.id()).setParameter("actor", actor).setParameter("key", key)
                .setParameter("expected", expected).setParameter("status", status).setParameter("response", response)
                .executeUpdate();
    }

    public Optional<Receipt> receipt(DocumentVersion version, UUID actor, String key) {
        List<?> rows = entities.createNativeQuery("""
                SELECT expected_revision, result_status, cast(response as text)
                FROM document.publish_receipts
                WHERE tenant_id=:tenant AND workspace_id=:workspace AND document_version_id=:version
                  AND actor_id=:actor AND idempotency_key=:key
                """, Object[].class).setParameter("tenant", version.tenantId())
                .setParameter("workspace", version.workspaceId()).setParameter("version", version.id())
                .setParameter("actor", actor).setParameter("key", key).getResultList();
        return rows.stream().findFirst().map(Object[].class::cast)
                .map(row -> new Receipt(((Number) row[0]).longValue(), ((Number) row[1]).intValue(), (String) row[2]));
    }

    public record Receipt(long expectedRevision, int status, String response) {}
}
