package com.livingdocs.document.repository;

import jakarta.persistence.EntityManager;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Creator/editor attribution and persisted source binding used by approval guards. Requires an open transaction. */
@Repository
@Transactional(propagation = Propagation.MANDATORY)
@RequiredArgsConstructor
public class ApprovalAttributionRepository {
    private final EntityManager entities;

    public record SourceBindingRow(String targetKind, String targetRef, String configRevision) {}

    /** creator_actor_ref is written by the developer authoring slice as the creator identity UUID text. */
    public Optional<String> creator(UUID tenant, UUID version) {
        var rows = entities.createNativeQuery("""
                SELECT creator_actor_ref FROM document.document_versions
                WHERE tenant_id = :tenant AND document_version_id = :version
                """, String.class)
                .setParameter("tenant", tenant).setParameter("version", version).getResultList();
        return rows.isEmpty() ? Optional.empty() : Optional.ofNullable(rows.getFirst());
    }

    public boolean editedBy(UUID tenant, UUID version, UUID actor) {
        var count = ((Number) entities.createNativeQuery("""
                SELECT count(*) FROM document.content_revisions
                WHERE tenant_id = :tenant AND document_version_id = :version AND editor_identity_id = :actor
                """, Long.class)
                .setParameter("tenant", tenant).setParameter("version", version).setParameter("actor", actor)
                .getSingleResult()).longValue();
        return count > 0;
    }

    public Optional<SourceBindingRow> sourceBinding(UUID tenant, UUID version) {
        var rows = entities.createNativeQuery("""
                SELECT source_target_kind, source_target_ref, source_config_revision
                FROM document.document_versions
                WHERE tenant_id = :tenant AND document_version_id = :version
                """, Object[].class)
                .setParameter("tenant", tenant).setParameter("version", version).getResultList();
        if (rows.isEmpty()) return Optional.empty();
        var row = rows.getFirst();
        return Optional.of(new SourceBindingRow((String) row[0], (String) row[1], (String) row[2]));
    }
}
