package com.livingdocs.document.repository;

import com.livingdocs.document.entity.CollectionEntity;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Repository for tenant-scoped document collection lookups and share locking. */
public interface CollectionJpaRepository extends JpaRepository<CollectionEntity, UUID> {
    Optional<CollectionEntity> findByTenantIdAndId(UUID tenantId, UUID id);

    @Query("""
            SELECT c FROM CollectionEntity c
            WHERE c.tenantId = :tenantId AND c.workspaceId = :workspaceId
              AND c.status = 'ACTIVE' AND c.archivedAt IS NULL
            ORDER BY lower(trim(c.name)), c.id
            """)
    Page<CollectionEntity> findActiveInWorkspace(UUID tenantId, UUID workspaceId, Pageable pageable);

    @Modifying
    @Query(value = """
            WITH created AS (
                INSERT INTO document.document_collections (collection_id, tenant_id, workspace_id, name, status)
                VALUES (:collectionId, :tenantId, :workspaceId, :name, 'ACTIVE')
                ON CONFLICT (tenant_id, workspace_id, lower(btrim(name)))
                    WHERE status = 'ACTIVE' AND archived_at IS NULL DO NOTHING
                RETURNING collection_id, tenant_id, workspace_id
            )
            INSERT INTO document.collection_audits
                (tenant_id, workspace_id, collection_id, actor_identity_id, action,
                 correlation_id, decision_id, authz_revision)
            SELECT tenant_id, workspace_id, collection_id, :actorId, 'COLLECTION_CREATED',
                   :correlationId, :decisionId, :revision
              FROM created
            """, nativeQuery = true)
    int insertActiveWithAudit(UUID collectionId, UUID tenantId, UUID workspaceId, String name,
                              UUID actorId, String correlationId, UUID decisionId, long revision);

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("SELECT c FROM CollectionEntity c WHERE c.tenantId = :tenantId AND c.id = :id")
    Optional<CollectionEntity> findByTenantIdAndIdForShare(@Param("tenantId") UUID tenantId, @Param("id") UUID id);
}
