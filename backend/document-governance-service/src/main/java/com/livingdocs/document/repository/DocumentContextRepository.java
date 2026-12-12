package com.livingdocs.document.repository;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class DocumentContextRepository {
    private final EntityManager entities;

    public Optional<Snapshot> read(UUID tenant, UUID workspace, UUID repository, UUID document, boolean withText) {
        List<?> rows = entities.createNativeQuery("""
                SELECT d.status, v.document_version_id, v.version_no, v.revision, v.state, v.source_sha,
                       v.source_target_kind, v.source_target_ref, v.source_config_revision,
                       cr.content_revision_id, cr.content_hash, cr.hash_algorithm, cr.content_format,
                       cr.provenance_verified, octet_length(cr.content_text),
                       CASE WHEN :withText AND octet_length(cr.content_text) <= 262144
                            THEN cr.content_text END
                FROM document.documents d
                JOIN document.document_collections c ON c.tenant_id=d.tenant_id AND c.collection_id=d.collection_id
                LEFT JOIN LATERAL (
                    SELECT dv.* FROM document.document_versions dv
                    WHERE dv.tenant_id=d.tenant_id AND dv.document_id=d.document_id
                      AND (dv.published_at IS NOT NULL OR dv.state='PUBLISHED')
                    ORDER BY dv.version_no DESC LIMIT 1
                ) v ON true
                LEFT JOIN LATERAL (
                    SELECT min(a.metadata->>'contentRevisionId') AS revision_id
                    FROM document.document_audits a
                    WHERE a.tenant_id=d.tenant_id AND a.document_id=d.document_id
                      AND a.document_version_id=v.document_version_id
                      AND a.workspace_id=c.workspace_id AND a.repository_connection_id=d.repository_connection_id
                      AND a.action='DOCUMENT_PUBLISHED' AND a.new_state='PUBLISHED'
                      AND a.metadata->>'newRevision'=cast(v.revision AS text)
                    HAVING count(*)=1
                ) receipt ON true
                LEFT JOIN document.content_revisions cr ON cr.tenant_id=d.tenant_id
                    AND cr.document_version_id=v.document_version_id
                    AND cast(cr.content_revision_id AS text)=receipt.revision_id
                WHERE d.tenant_id=:tenant AND c.workspace_id=:workspace
                  AND d.repository_connection_id=:repository AND d.document_id=:document
                """).setParameter("tenant", tenant).setParameter("workspace", workspace)
                .setParameter("repository", repository).setParameter("document", document)
                .setParameter("withText", withText).getResultList();
        return rows.stream().findFirst().map(Object[].class::cast).map(row ->
                new Snapshot((String) row[0], (UUID) row[1], (Integer) row[2], (Long) row[3],
                        (String) row[4], (String) row[5], (String) row[6], (String) row[7], (String) row[8],
                        (UUID) row[9], (String) row[10], (String) row[11], (String) row[12],
                        Boolean.TRUE.equals(row[13]), (Integer) row[14], (String) row[15]));
    }

    public record Snapshot(String documentState, UUID versionId, Integer versionNo, Long revision,
                           String versionState, String sourceSha, String targetKind, String targetRef,
                           String configRevision, UUID contentRevisionId, String hash, String algorithm,
                           String format, boolean verified, Integer contentBytes, String content) {}
}
