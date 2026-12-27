package com.livingdocs.document.repository;

import com.livingdocs.document.dto.request.DocumentCandidateRequest;
import com.livingdocs.document.entity.*;
import com.livingdocs.document.exception.ReviewIdempotencyConflictException;
import com.livingdocs.document.model.DocumentCandidateOperation;
import com.livingdocs.document.model.DocumentCandidateOperation.Scope;
import com.livingdocs.document.model.DocumentVersion;
import jakarta.persistence.EntityManager;
import java.util.Optional;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class DocumentCandidateRepository {
    private final JdbcTemplate jdbc;
    private final EntityManager entities;

    public void bind(Scope scope) {
        jdbc.queryForObject("""
                SELECT set_config('app.tenant_id', ?, true) || set_config('app.candidate_workspace_id', ?, true)
                    || set_config('app.candidate_repository_id', ?, true)
                """, String.class, scope.tenantId().toString(), scope.workspaceId().toString(),
                scope.repositoryConnectionId().toString());
    }

    public boolean lockDocument(Scope scope, UUID document) {
        var selected = jdbc.queryForList("""
                SELECT d.document_id FROM document.documents d
                JOIN document.document_collections c ON c.tenant_id=d.tenant_id AND c.collection_id=d.collection_id
                WHERE d.tenant_id=? AND c.workspace_id=? AND d.repository_connection_id=? AND d.document_id=?
                  AND d.status='ACTIVE' AND c.status='ACTIVE' FOR UPDATE OF d
                """, UUID.class, scope.tenantId(), scope.workspaceId(), scope.repositoryConnectionId(), document);
        if (selected.isEmpty()) return false;
        jdbc.queryForList("""
                SELECT document_version_id FROM document.document_versions WHERE tenant_id=? AND document_id=?
                ORDER BY version_no FOR UPDATE
                """, UUID.class, scope.tenantId(), document);
        return true;
    }

    public void lockOperation(Scope scope, UUID operation, String key) {
        var prefix = "document-candidate:" + scope.tenantId() + ":" + scope.workspaceId() + ":"
                + scope.repositoryConnectionId() + ":";
        for (String value : java.util.stream.Stream.of("operation:" + operation, "key:" + key).sorted().toList()) {
            jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {}, prefix + value);
        }
    }

    public Optional<DocumentCandidateOperation> receipt(Scope scope, UUID operation, String key) {
        var receipts = jdbc.query("""
                SELECT operation_id, draft_version_id, published_version_id, idempotency_key,
                       request_fingerprint, confidence_band
                FROM document.document_candidate_receipts
                WHERE tenant_id=? AND workspace_id=? AND repository_connection_id=?
                  AND (operation_id=? OR idempotency_key=?)
                """, (rs, row) -> new DocumentCandidateOperation(rs.getObject(1, UUID.class),
                        rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5),
                        rs.getString(6)), scope.tenantId(), scope.workspaceId(), scope.repositoryConnectionId(), operation, key);
        if (receipts.size() > 1) throw new ReviewIdempotencyConflictException();
        return receipts.stream().findFirst();
    }

    public boolean confirmsAttribution(Scope scope, DocumentVersion draft, UUID execution, UUID publishedBase) {
        bind(scope);
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM document.document_candidate_receipts
                  WHERE tenant_id=? AND workspace_id=? AND repository_connection_id=?
                    AND document_id=? AND draft_version_id=? AND execution_id=? AND published_version_id=?
                    AND target_ref=? AND source_head_sha=?)
                """, Boolean.class, scope.tenantId(), scope.workspaceId(), scope.repositoryConnectionId(),
                draft.documentId(), draft.id(), execution, publishedBase, draft.sourceTargetRef(), draft.sourceSha()));
    }

    public boolean hasDraftConflict(Scope scope, DocumentCandidateRequest request) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM document.document_versions WHERE tenant_id=? AND document_id=?
                    AND state IN ('DRAFT','IN_REVIEW','APPROVED','NEEDS_REVALIDATION'))
                    OR EXISTS (SELECT 1 FROM document.document_candidate_receipts WHERE tenant_id=?
                       AND workspace_id=? AND repository_connection_id=? AND document_id=?
                       AND target_ref=? AND source_head_sha=? AND target_generation=?)
                """, Boolean.class, scope.tenantId(), request.documentId(), scope.tenantId(), scope.workspaceId(),
                scope.repositoryConnectionId(), request.documentId(), request.source().targetRef(),
                request.source().headSha(), request.source().targetGeneration()));
    }

    public Optional<String> mappedPath(Scope scope, DocumentCandidateRequest request, UUID bindingId) {
        return jdbc.queryForList("""
                  SELECT l.source_path FROM document.source_mapping_assessments a
                  JOIN document.source_links l ON l.tenant_id=a.tenant_id AND l.document_id=a.document_id
                       AND l.document_version_id=a.document_version_id AND l.repository_connection_id=a.repository_connection_id
                  WHERE a.tenant_id=? AND a.document_id=? AND a.document_version_id=?
                    AND a.repository_connection_id=? AND a.completeness='COMPLETE' AND l.source_link_id=?
                """, String.class, scope.tenantId(), request.documentId(), request.publishedVersionId(),
                scope.repositoryConnectionId(), bindingId).stream().findFirst();
    }

    /** Only an unambiguous file binding on the exact Published version can anchor a chain. */
    public List<UUID> fileBindings(Scope scope, DocumentCandidateRequest request, String path) {
        return jdbc.queryForList("""
                SELECT l.source_link_id FROM document.source_links l
                  JOIN document.source_mapping_assessments a
                    USING (tenant_id, document_id, document_version_id, repository_connection_id)
                 WHERE l.tenant_id=? AND l.document_id=? AND l.document_version_id=?
                   AND l.repository_connection_id=? AND a.completeness='COMPLETE'
                   AND l.source_path=? AND l.symbol IS NULL
                """, UUID.class, scope.tenantId(), request.documentId(), request.publishedVersionId(),
                scope.repositoryConnectionId(), path);
    }

    public record Publication(UUID documentId, UUID versionId, UUID contentId, String headSha, String content,
                              String contentHash, String materializedEvidence) {}

    public Optional<Publication> publication(Scope scope, UUID operationId) {
        var results = jdbc.query("""
                SELECT r.document_id, r.draft_version_id, c.content_revision_id, v.source_sha,
                       c.content_text, c.content_hash, a.metadata::text AS materialized_evidence
                  FROM document.document_candidate_receipts r
                  JOIN document.document_versions v ON v.tenant_id=r.tenant_id AND v.document_id=r.document_id
                       AND v.document_version_id=r.draft_version_id AND v.state='PUBLISHED'
                       AND v.source_sha=r.source_head_sha
                  JOIN document.document_audits a ON a.tenant_id=r.tenant_id AND a.workspace_id=r.workspace_id
                       AND a.repository_connection_id=r.repository_connection_id AND a.document_id=r.document_id
                       AND a.document_version_id=v.document_version_id AND a.action='DOCUMENT_CANDIDATE_MATERIALIZED'
                       AND a.metadata->>'operationId'=r.operation_id::text
                  JOIN document.document_audits p ON p.tenant_id=r.tenant_id AND p.workspace_id=r.workspace_id
                       AND p.repository_connection_id=r.repository_connection_id AND p.document_id=r.document_id
                       AND p.document_version_id=v.document_version_id AND p.action='DOCUMENT_PUBLISHED'
                  JOIN document.content_revisions c ON c.tenant_id=r.tenant_id AND c.document_version_id=v.document_version_id
                       AND c.content_revision_id::text=p.metadata->>'contentRevisionId'
                       AND c.content_format='MARKDOWN' AND c.provenance_verified
                 WHERE r.tenant_id=? AND r.workspace_id=? AND r.repository_connection_id=? AND r.operation_id=?
                """, (rs, row) -> new Publication(rs.getObject("document_id", UUID.class),
                rs.getObject("draft_version_id", UUID.class), rs.getObject("content_revision_id", UUID.class),
                rs.getString("source_sha"), rs.getString("content_text"), rs.getString("content_hash"),
                rs.getString("materialized_evidence")), scope.tenantId(), scope.workspaceId(),
                scope.repositoryConnectionId(), operationId);
        return results.size() == 1 ? Optional.of(results.getFirst()) : Optional.empty();
    }

    public void persistVersion(DocumentVersionEntity version) {
        entities.persist(version);
        entities.flush();
    }

    public void persistContent(DocumentContentRevisionEntity content, DocumentEvidenceEntity evidence, DocumentAuditEntity audit) {
        entities.persist(content);
        entities.persist(evidence);
        entities.persist(audit);
        entities.flush();
    }

    public void inheritMapping(Scope scope, UUID base, UUID draft) {
        jdbc.update("""
                INSERT INTO document.source_links (source_link_id,tenant_id,document_id,document_version_id,
                                                   repository_connection_id,source_path,symbol,section_ref)
                SELECT gen_random_uuid(),tenant_id,document_id,?,repository_connection_id,source_path,symbol,section_ref
                  FROM document.source_links
                 WHERE tenant_id=? AND document_version_id=? AND repository_connection_id=?
                """, draft, scope.tenantId(), base, scope.repositoryConnectionId());
        jdbc.update("""
                INSERT INTO document.source_mapping_assessments (tenant_id,document_id,document_version_id,
                      repository_connection_id,completeness,assessed_by_identity_id,authorization_decision_id,assessed_at)
                SELECT tenant_id,document_id,?,repository_connection_id,completeness,
                       assessed_by_identity_id,authorization_decision_id,assessed_at
                  FROM document.source_mapping_assessments
                 WHERE tenant_id=? AND document_version_id=? AND repository_connection_id=?
                """, draft, scope.tenantId(), base, scope.repositoryConnectionId());
    }

    public void save(Scope scope, DocumentCandidateRequest request, String key, String fingerprint, UUID draft) {
        jdbc.update("""
                INSERT INTO document.document_candidate_receipts (tenant_id,workspace_id,repository_connection_id,
                    operation_id,idempotency_key,request_fingerprint,document_id,published_version_id,draft_version_id,
                    target_ref,source_head_sha,target_generation,execution_id,confidence_band)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, scope.tenantId(), scope.workspaceId(), scope.repositoryConnectionId(), request.operationId(), key,
                fingerprint, request.documentId(), request.publishedVersionId(), draft, request.source().targetRef(),
                request.source().headSha(), request.source().targetGeneration(), request.executionId(), request.evidence().band());
    }
}
