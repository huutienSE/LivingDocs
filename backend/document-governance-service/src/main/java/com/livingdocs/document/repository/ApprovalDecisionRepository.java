package com.livingdocs.document.repository;

import com.livingdocs.document.entity.ApprovalDecisionEntity;
import com.livingdocs.document.entity.DocumentAuditEntity;
import com.livingdocs.document.entity.OutboxEventEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import lombok.RequiredArgsConstructor;

/** Persistence for Manager decisions, their audit row, and outbox rows. Requires an open transaction. */
@Repository
@Transactional(propagation = Propagation.MANDATORY)
@RequiredArgsConstructor
public class ApprovalDecisionRepository {
    private final ApprovalDecisionJpaRepository decisions;
    private final OutboxEventJpaRepository outbox;
    private final DocumentAuditJpaRepository audits;

    public Optional<ApprovalDecisionEntity> findRequest(UUID tenant, UUID version, UUID approver, String key) {
        return decisions.findByTenantIdAndVersionIdAndApproverIdAndIdempotencyKey(tenant, version, approver, key);
    }

    public int nextRound(UUID tenant, UUID version) {
        return decisions.nextRound(tenant, version);
    }

    public Optional<String> responseSnapshot(UUID tenant, UUID id) {
        return Optional.ofNullable(decisions.responseSnapshot(tenant, id));
    }

    public Page<ApprovalDecisionEntity> page(UUID tenant, UUID version, Pageable pageable) {
        return decisions.findByTenantIdAndVersionId(tenant, version, pageable);
    }

    public void insert(ApprovalDecisionEntity decision) {
        decisions.saveAndFlush(decision);
    }

    public void insertAudit(DocumentAuditEntity audit) {
        audits.saveAndFlush(audit);
    }

    public void insertOutbox(OutboxEventEntity event) {
        outbox.saveAndFlush(event);
    }
}
