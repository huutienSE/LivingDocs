package com.livingdocs.document.repository;

import com.livingdocs.document.entity.ApprovalAssignmentEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/** Tenant-scoped access to Manager approval assignments (API-126). */
public interface ApprovalAssignmentJpaRepository extends JpaRepository<ApprovalAssignmentEntity, UUID> {
    Optional<ApprovalAssignmentEntity> findFirstByTenantIdAndDocumentVersionIdAndStatus(
            UUID tenantId, UUID documentVersionId, String status);
}
