package com.livingdocs.document.repository;

import com.livingdocs.document.entity.ApprovalDecisionEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface ApprovalDecisionJpaRepository extends JpaRepository<ApprovalDecisionEntity, UUID> {
    Optional<ApprovalDecisionEntity> findByTenantIdAndVersionIdAndApproverIdAndIdempotencyKey(
            UUID tenantId, UUID versionId, UUID approverId, String idempotencyKey);

    Page<ApprovalDecisionEntity> findByTenantIdAndVersionId(UUID tenantId, UUID versionId, Pageable pageable);

    @Query("SELECT COALESCE(MAX(d.roundNo), 0) + 1 FROM ApprovalDecisionEntity d WHERE d.tenantId = :tenant AND d.versionId = :version")
    int nextRound(UUID tenant, UUID version);

    @Query("SELECT d.responseSnapshot FROM ApprovalDecisionEntity d WHERE d.tenantId = :tenant AND d.id = :id")
    String responseSnapshot(UUID tenant, UUID id);
}
