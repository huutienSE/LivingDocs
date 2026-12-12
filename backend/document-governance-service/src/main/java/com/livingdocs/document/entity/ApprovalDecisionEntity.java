package com.livingdocs.document.entity;

import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.ManagerDecisionAction;
import com.livingdocs.document.model.ReviewStage;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Persistable;

/** Append-only manager approval history; runtime database grants remain the final write boundary. */
@Entity
@Table(name = "approval_decisions", schema = "document")
@Immutable
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class ApprovalDecisionEntity implements Persistable<UUID> {
    @Transient
    @Builder.Default
    private boolean newEntity = true;

    @Override
    public boolean isNew() {
        return newEntity;
    }

    @PostLoad
    @PostPersist
    private void markStored() {
        newEntity = false;
    }

    @Id
    @Column(name = "approval_decision_id")
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "document_version_id", nullable = false)
    private UUID versionId;

    @Column(name = "approver_identity_id", nullable = false)
    private UUID approverId;

    @Enumerated(EnumType.STRING)
    @Column(name = "decision", nullable = false, length = 32)
    private ManagerDecisionAction decision;

    @Column(name = "reason", columnDefinition = "text")
    private String reason;

    @Column(name = "round_no", nullable = false)
    private int roundNo;

    @Column(name = "idempotency_key", length = 128)
    private String idempotencyKey;

    @Column(name = "expected_revision")
    private Long expectedRevision;

    @Column(name = "resulting_revision")
    private Long resultingRevision;

    @Enumerated(EnumType.STRING)
    @Column(name = "resulting_state", length = 32)
    private DocumentState resultingState;

    @Enumerated(EnumType.STRING)
    @Column(name = "resulting_stage", length = 32)
    private ReviewStage resultingStage;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "evidence_refs", nullable = false, columnDefinition = "jsonb")
    private String evidenceRefsJson;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "response_snapshot", columnDefinition = "jsonb")
    private String responseSnapshot;

    @Column(name = "decided_at", nullable = false)
    private Instant decidedAt;
    @Column(name = "approved_content_revision_id") private UUID approvedContentRevisionId;
    @Column(name = "approved_content_hash_algorithm", length = 40) private String approvedContentHashAlgorithm;
    @Column(name = "approved_content_hash", length = 64) private String approvedContentHash;
}
