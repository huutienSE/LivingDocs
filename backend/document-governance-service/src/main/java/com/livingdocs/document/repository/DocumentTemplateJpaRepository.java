package com.livingdocs.document.repository;

import com.livingdocs.document.entity.DocumentTemplateEntity;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DocumentTemplateJpaRepository extends JpaRepository<DocumentTemplateEntity, UUID> {
    Optional<DocumentTemplateEntity> findByTenantIdAndId(UUID tenantId, UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM DocumentTemplateEntity t WHERE t.tenantId = :tenantId AND t.id = :id")
    Optional<DocumentTemplateEntity> findByTenantIdAndIdForUpdate(@Param("tenantId") UUID tenantId, @Param("id") UUID id);

    @Query("""
            SELECT t FROM DocumentTemplateEntity t
            WHERE t.tenantId = :tenantId
              AND t.status <> 'RETIRED'
              AND ((t.scopeType = 'WORKSPACE' AND t.scopeRef = :workspaceId)
                   OR (t.scopeType = 'TENANT' AND t.scopeRef = :tenantId))
              AND (:kind IS NULL OR t.documentType = :kind)
            ORDER BY t.updatedAt DESC, t.id ASC
            """)
    Page<DocumentTemplateEntity> findActiveLibrary(
            @Param("tenantId") UUID tenantId,
            @Param("workspaceId") UUID workspaceId,
            @Param("kind") String kind,
            Pageable pageable);
}
