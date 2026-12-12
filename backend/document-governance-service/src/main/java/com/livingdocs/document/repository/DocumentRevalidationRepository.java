package com.livingdocs.document.repository;

import com.livingdocs.document.model.RevalidationResult;
import com.livingdocs.document.exception.RevalidationException;
import com.livingdocs.document.exception.ReviewRevisionConflictException;
import com.livingdocs.document.model.DocumentVersion;
import com.livingdocs.document.model.RevalidationStage;
import com.livingdocs.document.model.SourceReviewValidation;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class DocumentRevalidationRepository {
    private final EntityManager entities;
    private final DocumentVersionJpaRepository versions;
    private final DocumentContentRevisionJpaRepository contents;
    private final JsonMapper json;

    public record Checkpoint(UUID auditId, RevalidationStage prior, UUID contentId) {}

    public Checkpoint checkpoint(DocumentVersion version) {
        var rows = entities.createNativeQuery("""
                SELECT document_audit_id, metadata->>'priorCheckpoint', previous_state,
                       metadata->>'newRevision', source_sha, metadata->>'contentRevisionId'
                FROM document.document_audits
                WHERE tenant_id=:tenant AND document_id=:document AND document_version_id=:version
                  AND workspace_id=:workspace AND repository_connection_id=:repository
                  AND new_state='NEEDS_REVALIDATION' AND previous_state <> 'NEEDS_REVALIDATION'
                ORDER BY occurred_at DESC, document_audit_id DESC LIMIT 1
                """, Object[].class).setParameter("tenant", version.tenantId()).setParameter("document", version.documentId())
                .setParameter("version", version.id()).setParameter("workspace", version.workspaceId())
                .setParameter("repository", version.repositoryConnectionId()).getResultList();
        if (rows.isEmpty()) throw RevalidationException.invalidCheckpoint();
        Object[] row = (Object[]) rows.getFirst();
        RevalidationStage prior;
        try {
            prior = RevalidationStage.valueOf(String.valueOf(row[1]));
        } catch (IllegalArgumentException badStage) {
            throw RevalidationException.invalidCheckpoint();
        }
        if (!prior.state.name().equals(row[2]) || !Long.toString(version.revision()).equals(row[3])
                || !version.sourceSha().equals(row[4])) throw RevalidationException.invalidCheckpoint();
        UUID contentId = contents.findFirstByTenantIdAndVersionIdOrderByRevisionNoDesc(version.tenantId(), version.id())
                .map(content -> content.getId()).orElse(null);
        if (prior == RevalidationStage.APPROVED && (contentId == null || !contentId.toString().equals(row[5]))) {
            throw RevalidationException.invalidCheckpoint();
        }
        return new Checkpoint((UUID) row[0], prior, contentId);
    }

    public void record(DocumentVersion version, Checkpoint checkpoint, SourceReviewValidation receipt,
                       RevalidationResult result) {
        if (result.revision() > version.revision()) {
            var entity = versions.findById(version.id()).orElseThrow(ReviewRevisionConflictException::new);
            entity.restoreCheckpoint(result.resultingState(), result.resultingReviewStage(), result.evaluatedHeadSha());
            versions.flush();
            if (entity.getRevision() != result.revision()) throw new ReviewRevisionConflictException();
        }
        entities.createNativeQuery("""
                INSERT INTO document.revalidation_records
                    (revalidation_id, tenant_id, document_version_id, validation_id, prior_stage, outcome,
                     checked_at, prior_revision, resulting_revision, previous_source_sha, evaluated_head_sha,
                     evidence_status, source_receipt, checkpoint_audit_id, content_revision_id)
                VALUES (:id, :tenant, :version, :validation, :stage, :outcome, :checked, :prior, :resulting,
                        :previousSha, :head, :evidence, cast(:receipt as jsonb), :checkpoint, :content)
                """).setParameter("id", result.revalidationId()).setParameter("tenant", version.tenantId())
                .setParameter("version", version.id()).setParameter("validation", UUID.fromString(receipt.validationId()))
                .setParameter("stage", result.priorStage().name()).setParameter("outcome", result.outcome())
                .setParameter("checked", result.checkedAt()).setParameter("prior", version.revision())
                .setParameter("resulting", result.revision()).setParameter("previousSha", version.sourceSha())
                .setParameter("head", result.evaluatedHeadSha()).setParameter("evidence", result.evidenceStatus())
                .setParameter("receipt", json.writeValueAsString(receipt)).setParameter("checkpoint", checkpoint.auditId())
                .setParameter("content", checkpoint.contentId()).executeUpdate();
    }
}
