package com.livingdocs.document.repository;

import com.livingdocs.document.entity.DocumentAuditEntity;
import com.livingdocs.document.exception.ReviewRevisionConflictException;
import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.DocumentVersion;
import jakarta.persistence.EntityManager;
import java.time.Instant;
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

    public Receipt save(DocumentVersion version, UUID actor, String key, long expected, int status, String response) {
        entities.createNativeQuery("""
                INSERT INTO document.publish_receipts
                    (tenant_id, workspace_id, document_version_id, actor_id, idempotency_key,
                     expected_revision, result_status, response)
                VALUES (:tenant, :workspace, :version, :actor, :key, :expected, :status, cast(:response as jsonb))
                """).setParameter("tenant", version.tenantId()).setParameter("workspace", version.workspaceId())
                .setParameter("version", version.id()).setParameter("actor", actor).setParameter("key", key)
                .setParameter("expected", expected).setParameter("status", status).setParameter("response", response)
                .executeUpdate();
        return receipt(version, actor, key).orElseThrow();
    }

    public Optional<Receipt> receipt(DocumentVersion version, UUID actor, String key) {
        return entities.createNativeQuery("""
                SELECT expected_revision, result_status, cast(response as text)
                FROM document.publish_receipts
                WHERE tenant_id=:tenant AND workspace_id=:workspace AND document_version_id=:version
                  AND actor_id=:actor AND idempotency_key=:key
                """, Object[].class).setParameter("tenant", version.tenantId())
                .setParameter("workspace", version.workspaceId()).setParameter("version", version.id())
                .setParameter("actor", actor).setParameter("key", key).getResultList().stream().findFirst()
                .map(row -> new Receipt(((Number) row[0]).longValue(), ((Number) row[1]).intValue(), (String) row[2]));
    }

    public record Receipt(long expectedRevision, int status, String response) {}
}
