package com.livingdocs.document.entity;

import com.livingdocs.document.model.*;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.*;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Read-only invoker view. Source-qualified keys also prevent cross-table UUID collisions. */
@Entity
@Table(name = "review_history", schema = "document")
@Immutable
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class ReviewHistoryEntry {
    @Id @Column(name = "event_key", columnDefinition = "text") private String id;
    @Column(name = "tenant_id") private UUID tenantId;
    @Column(name = "version_id") private UUID versionId;
    @Enumerated(EnumType.STRING) @Column(columnDefinition = "text") private ReviewHistoryOrigin origin;
    @Column(name = "actor_ref", columnDefinition = "text") private String actorRef;
    @Column(columnDefinition = "text") private String action;
    @Column(name = "occurred_at") private Instant occurredAt;
    @Enumerated(EnumType.STRING) @Column(name = "previous_state", length = 32) private DocumentState previousState;
    @Enumerated(EnumType.STRING) @Column(name = "new_state", length = 32) private DocumentState newState;
    @Column(name = "decision_id") private UUID decisionId;
    @Enumerated(EnumType.STRING) @Column(length = 32) private ReviewAction decision;
    @Column(columnDefinition = "text") private String feedback;
    @Column(columnDefinition = "text") private String note;
    @Column(name = "review_round") private Integer reviewRound;
    @Column(name = "expected_revision") private Long expectedRevision;
    @Column(name = "resulting_revision") private Long resultingRevision;
    @Enumerated(EnumType.STRING) @Column(name = "resulting_stage", length = 32) private ReviewStage resultingStage;
    @Column(name = "content_revision_no") private Integer contentRevisionNo;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name = "metadata", columnDefinition = "jsonb") private String metadataJson;
}
