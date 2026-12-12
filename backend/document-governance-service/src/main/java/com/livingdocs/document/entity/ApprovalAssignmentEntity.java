package com.livingdocs.document.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * API-126 row. At most one ACTIVE assignment per version (partial unique index);
 * reassignment marks the previous row SUPERSEDED inside the same transaction.
 */
@Entity
@Table(schema = "document", name = "approval_assignments")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ApprovalAssignmentEntity {
    public static final String ACTIVE = "ACTIVE";
    public static final String SUPERSEDED = "SUPERSEDED";

    @Id
    @Column(name = "assignment_id", updatable = false)
    private UUID id;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;

    @Column(name = "document_version_id", nullable = false, updatable = false)
    private UUID documentVersionId;

    @Column(name = "assignee_identity_id", nullable = false, updatable = false)
    private UUID assigneeIdentityId;

    @Column(name = "assigned_by_identity_id", nullable = false, updatable = false)
    private UUID assignedByIdentityId;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Column(name = "reason", length = 1000, updatable = false)
    private String reason;

    @Column(name = "correlation_id", nullable = false, length = 64, updatable = false)
    private String correlationId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public static ApprovalAssignmentEntity active(UUID tenantId, UUID documentVersionId, UUID assigneeIdentityId,
                                                  UUID assignedByIdentityId, String reason, String correlationId,
                                                  Instant now) {
        var entity = new ApprovalAssignmentEntity();
        entity.id = UUID.randomUUID();
        entity.tenantId = tenantId;
        entity.documentVersionId = documentVersionId;
        entity.assigneeIdentityId = assigneeIdentityId;
        entity.assignedByIdentityId = assignedByIdentityId;
        entity.status = ACTIVE;
        entity.reason = reason;
        entity.correlationId = correlationId;
        entity.createdAt = now;
        return entity;
    }

    public void supersede() {
        this.status = SUPERSEDED;
    }
}
