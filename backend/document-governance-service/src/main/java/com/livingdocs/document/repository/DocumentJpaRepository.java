package com.livingdocs.document.repository;

import com.livingdocs.document.entity.DocumentEntity;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DocumentJpaRepository extends JpaRepository<DocumentEntity, UUID> {
    Optional<DocumentEntity> findByTenantIdAndId(UUID tenantId, UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM DocumentEntity d WHERE d.tenantId = :tenantId AND d.id = :id")
    Optional<DocumentEntity> findByTenantIdAndIdForUpdate(UUID tenantId, UUID id);

    @Query("""
            SELECT d FROM DocumentEntity d
            JOIN CollectionEntity c ON c.tenantId = d.tenantId AND c.id = d.collectionId
            WHERE d.tenantId = :tenantId
              AND c.workspaceId = :workspaceId
              AND (d.repositoryConnectionId IS NULL OR d.repositoryConnectionId IN :repositoryIds)
            """)
    Page<DocumentEntity> findWorkspaceDocumentsWithRepositories(
            @Param("tenantId") UUID tenantId,
            @Param("workspaceId") UUID workspaceId,
            @Param("repositoryIds") Collection<UUID> repositoryIds,
            Pageable pageable);

    @Query("""
            SELECT d FROM DocumentEntity d
            JOIN CollectionEntity c ON c.tenantId = d.tenantId AND c.id = d.collectionId
            WHERE d.tenantId = :tenantId
              AND c.workspaceId = :workspaceId
              AND d.repositoryConnectionId IS NULL
            """)
    Page<DocumentEntity> findWorkspaceDocumentsWithoutRepositories(
            @Param("tenantId") UUID tenantId,
            @Param("workspaceId") UUID workspaceId,
            Pageable pageable);
}
