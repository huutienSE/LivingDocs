package com.livingdocs.document.repository;

import jakarta.persistence.EntityManager;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class TemplateAuditRepository {
    private final EntityManager entityManager;

    public void record(UUID tenantId, UUID templateId, UUID templateVersionId, String scopeType,
            UUID scopeRef, UUID actorIdentityId, String action, String correlationId) {
        entityManager.createNativeQuery("""
                INSERT INTO document.template_audits
                    (tenant_id, template_id, template_version_id, scope_type, scope_ref,
                     actor_identity_id, action, correlation_id)
                VALUES (:tenantId, :templateId, :templateVersionId, :scopeType, :scopeRef,
                        :actorIdentityId, :action, :correlationId)
                """)
                .setParameter("tenantId", tenantId)
                .setParameter("templateId", templateId)
                .setParameter("templateVersionId", templateVersionId)
                .setParameter("scopeType", scopeType)
                .setParameter("scopeRef", scopeRef)
                .setParameter("actorIdentityId", actorIdentityId)
                .setParameter("action", action)
                .setParameter("correlationId", correlationId == null ? "missing-correlation" : correlationId)
                .executeUpdate();
    }
}
