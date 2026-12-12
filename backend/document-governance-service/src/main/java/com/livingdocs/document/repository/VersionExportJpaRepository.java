package com.livingdocs.document.repository;

import com.livingdocs.document.entity.VersionExportEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

/** Tenant-scoped export requests and history (API-128/129). */
public interface VersionExportJpaRepository extends JpaRepository<VersionExportEntity, UUID> {
    Optional<VersionExportEntity> findFirstByTenantIdAndDocumentVersionIdAndRequestedByIdentityIdAndIdempotencyKey(
            UUID tenantId, UUID documentVersionId, UUID requestedByIdentityId, String idempotencyKey);

    Page<VersionExportEntity> findByTenantIdAndDocumentVersionIdOrderByCreatedAtDescIdDesc(
            UUID tenantId, UUID documentVersionId, Pageable pageable);
}
