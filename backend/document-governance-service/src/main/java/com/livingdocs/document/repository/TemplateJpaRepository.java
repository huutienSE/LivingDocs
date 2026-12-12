package com.livingdocs.document.repository;

import com.livingdocs.document.entity.DocumentTemplateEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TemplateJpaRepository extends JpaRepository<DocumentTemplateEntity, UUID> {
    Optional<DocumentTemplateEntity> findByTenantIdAndId(UUID tenantId, UUID id);

    @Modifying
    @Query(value = """
            WITH source_template AS MATERIALIZED (
                SELECT template_id, tenant_id, scope_ref, name, document_type
                FROM document.document_templates
                WHERE tenant_id = :tenantId
                  AND template_id = :sourceTemplateId
                  AND scope_type = 'WORKSPACE'
                  AND scope_ref = :workspaceId
            ),
            source_version AS MATERIALIZED (
                SELECT v.template_version_id, v.structure_ref, v.formatting_rules
                FROM document.template_versions v
                JOIN source_template t
                  ON t.tenant_id = v.tenant_id
                 AND t.template_id = v.template_id
                ORDER BY v.version_no DESC
                LIMIT 1
            ),
            created_template AS (
                INSERT INTO document.document_templates
                    (template_id, tenant_id, scope_type, scope_ref, name, document_type, status)
                SELECT :newTemplateId, tenant_id, 'WORKSPACE', scope_ref,
                       :newName, document_type, 'DRAFT'
                FROM source_template
                CROSS JOIN source_version
                RETURNING template_id, tenant_id
            ),
            created_version AS (
                INSERT INTO document.template_versions
                    (template_version_id, tenant_id, template_id, version_no,
                     structure_ref, formatting_rules)
                SELECT :newVersionId, t.tenant_id, t.template_id, 1,
                       v.structure_ref, v.formatting_rules
                FROM created_template t
                CROSS JOIN source_version v
                RETURNING template_version_id, tenant_id, template_id
            )
            INSERT INTO document.template_audits
                (tenant_id, workspace_id, template_id, source_template_id,
                 source_template_version_id, template_version_id, actor_ref,
                 action, decision_id, authz_revision, correlation_id, metadata)
            SELECT v.tenant_id, :workspaceId, v.template_id, :sourceTemplateId,
                   s.template_version_id, v.template_version_id, :actorRef,
                   'TEMPLATE_CLONED', :decisionId, :revision, :correlationId,
                   jsonb_build_object('sourceVersionNo', :sourceVersionNo)
            FROM created_version v
            CROSS JOIN source_version s
            """, nativeQuery = true)
    int cloneWithAudit(
            @Param("tenantId") UUID tenantId,
            @Param("workspaceId") UUID workspaceId,
            @Param("sourceTemplateId") UUID sourceTemplateId,
            @Param("newTemplateId") UUID newTemplateId,
            @Param("newVersionId") UUID newVersionId,
            @Param("newName") String newName,
            @Param("actorRef") String actorRef,
            @Param("decisionId") UUID decisionId,
            @Param("revision") long revision,
            @Param("correlationId") String correlationId,
            @Param("sourceVersionNo") int sourceVersionNo);
}
