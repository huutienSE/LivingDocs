package com.livingdocs.document.repository;

import com.livingdocs.document.entity.CollectionEntity;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Repository for tenant-scoped document collection lookups and share locking. */
public interface CollectionJpaRepository extends JpaRepository<CollectionEntity, UUID> {
    Optional<CollectionEntity> findByTenantIdAndId(UUID tenantId, UUID id);

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("SELECT c FROM CollectionEntity c WHERE c.tenantId = :tenantId AND c.id = :id")
    Optional<CollectionEntity> findByTenantIdAndIdForShare(@Param("tenantId") UUID tenantId, @Param("id") UUID id);
}
