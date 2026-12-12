package com.livingdocs.document.repository;

import com.livingdocs.document.entity.DocumentTemplateVersionEntity;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DocumentTemplateVersionJpaRepository extends JpaRepository<DocumentTemplateVersionEntity, UUID> {
    Optional<DocumentTemplateVersionEntity> findByTenantIdAndId(UUID tenantId, UUID id);

    Optional<DocumentTemplateVersionEntity> findTopByTenantIdAndTemplateIdOrderByVersionNoDesc(
            UUID tenantId, UUID templateId);

    @Query("""
            SELECT v FROM DocumentTemplateVersionEntity v
            WHERE v.tenantId = :tenantId
              AND v.templateId IN :templateIds
              AND v.versionNo = (
                  SELECT MAX(v2.versionNo) FROM DocumentTemplateVersionEntity v2
                  WHERE v2.tenantId = :tenantId AND v2.templateId = v.templateId
              )
            """)
    List<DocumentTemplateVersionEntity> findLatestVersionsForTemplates(
            @Param("tenantId") UUID tenantId,
            @Param("templateIds") Collection<UUID> templateIds);
}
