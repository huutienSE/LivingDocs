package com.livingdocs.document.entity;

import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.ManagerDecision;
import com.livingdocs.document.model.ReviewStage;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.*;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Append-only Manager decision history (approval_decisions). */
@Entity
@Table(name = "approval_decisions", schema = "document")
@Immutable
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class ApprovalDecisionEntity implements org.springframework.data.domain.Persistable<UUID> {
    @Transient @Builder.Default private boolean newEntity = true;
    @Override public boolean isNew() { return newEntity; }
    @PostLoad @PostPersist private void markStored() { newEntity = false; }

    @Id @Column(name = "approval_decision_id") private UUID id;
    @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "document_version_id", nullable = false) private UUID versionId;
    @Column(name = "approver_identity_id", nullable = false) private UUID approverId;
    @Enumerated(EnumType.STRING) @Column(name = "decision", nullable = false, length = 32) private ManagerDecision decision;
    @Column(name = "reason", columnDefinition = "text") private String reason;
    @Column(name = "decided_at", nullable = false) private Instant decidedAt;
    @Column(name = "round_no", nullable = false) private int roundNo;
    @Column(name = "idempotency_key", length = 128) private String idempotencyKey;
    @Column(name = "expected_revision") private Long expectedRevision;
    @Column(name = "resulting_revision") private Long resultingRevision;
    @Enumerated(EnumType.STRING) @Column(name = "from_state", length = 32) private DocumentState fromState;
    @Enumerated(EnumType.STRING) @Column(name = "from_stage", length = 32) private ReviewStage fromStage;
    @Enumerated(EnumType.STRING) @Column(name = "resulting_state", length = 32) private DocumentState resultingState;
    @Enumerated(EnumType.STRING) @Column(name = "resulting_stage", length = 32) private ReviewStage resultingStage;
    @Column(name = "source_evidence_ref", length = 128) private String sourceEvidenceRef;
    @Column(name = "correlation_id", length = 128) private String correlationId;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name = "response_snapshot", columnDefinition = "jsonb")
    private String responseSnapshot;
}
