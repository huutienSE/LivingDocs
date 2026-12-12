package com.livingdocs.document.entity;

import com.livingdocs.document.client.DocumentDraftSourceResolver.Snapshot;
import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.ReviewStage;
import com.livingdocs.document.model.ContentOrigin;
import jakarta.persistence.*;
import java.util.UUID;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** Provenance and attribution are set at creation. Workflow fields support existing transitions. */
@Entity
@Table(name = "document_versions", schema = "document")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DocumentVersionEntity {
    @Id
    @Column(name = "document_version_id", updatable = false)
    private UUID id;
    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;
    @Column(name = "document_id", nullable = false, updatable = false)
    private UUID documentId;
    @Column(name = "version_no", nullable = false, updatable = false)
    private int versionNo;
    @Column(name = "template_version_id", updatable = false)
    private UUID templateVersionId;
    @Column(name = "source_sha", length = 128)
    private String sourceSha;
    @Column(name = "source_target_kind", length = 32, updatable = false)
    private String sourceTargetKind;
    @Column(name = "source_target_ref", length = 255, updatable = false)
    private String sourceTargetRef;
    @Column(name = "source_comparison_sha", length = 128, updatable = false)
    private String sourceComparisonSha;
    @Column(name = "source_config_revision", length = 255, updatable = false)
    private String sourceConfigRevision;
    @Column(name = "source_captured_at", updatable = false)
    private Instant sourceCapturedAt;
    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private DocumentState state;
    @Enumerated(EnumType.STRING)
    @Column(name = "review_stage", length = 32)
    private ReviewStage reviewStage;
    @Version
    @Column(name = "revision", nullable = false)
    private long revision;

    @Column(name = "creator_actor_ref", updatable = false)
    private String creatorActorRef;
    @Column(name = "initiated_by_identity_id", updatable = false)
    private UUID initiatedByIdentityId;
    @Column(name = "created_at", updatable = false)
    private Instant createdAt;
    @Enumerated(EnumType.STRING)
    @Column(name = "origin", nullable = false, length = 32, updatable = false)
    private ContentOrigin origin = ContentOrigin.UNVERIFIED;

    public static DocumentVersionEntity draft(UUID documentId, int versionNo, UUID templateVersionId,
            UUID authorId, Snapshot source, Instant capturedAt, Instant createdAt) {
        var version = newDraft(documentId, versionNo, templateVersionId, source, capturedAt, createdAt);
        version.creatorActorRef = authorId.toString();
        version.initiatedByIdentityId = authorId;
        version.origin = ContentOrigin.HUMAN_AUTHORED;
        return version;
    }

    public static DocumentVersionEntity controlledDraft(UUID documentId, int versionNo, UUID templateVersionId,
            UUID executionId, Snapshot source, String comparisonSha, Instant capturedAt, Instant createdAt) {
        var version = newDraft(documentId, versionNo, templateVersionId, source, capturedAt, createdAt);
        version.creatorActorRef = executionId.toString();
        version.sourceComparisonSha = comparisonSha;
        version.origin = ContentOrigin.AI_GENERATED;
        return version;
    }

    private static DocumentVersionEntity newDraft(UUID documentId, int versionNo, UUID templateVersionId,
            Snapshot source, Instant capturedAt, Instant createdAt) {
        var version = new DocumentVersionEntity();
        version.id = UUID.randomUUID();
        version.tenantId = source.scope().tenantId();
        version.documentId = documentId;
        version.versionNo = versionNo;
        version.templateVersionId = templateVersionId;
        version.sourceSha = source.resolvedSha();
        version.sourceTargetKind = source.targetKind().name();
        version.sourceTargetRef = source.targetRef();
        version.sourceConfigRevision = source.configRevision();
        version.sourceCapturedAt = capturedAt;
        version.state = DocumentState.DRAFT;
        version.createdAt = createdAt;
        return version;
    }

    @Column(name = "published_at")
    private Instant publishedAt;

    public void restoreCheckpoint(DocumentState restored, ReviewStage stage, String verifiedSha) {
        if (state != DocumentState.NEEDS_REVALIDATION) throw new IllegalStateException("No stale checkpoint");
        sourceSha = verifiedSha;
        review(restored, stage);
    }

    public void recordPublishTransition(DocumentState next, Instant publishedAt) {
        review(next, null);
        this.publishedAt = publishedAt;
    }

    public void review(DocumentState state, ReviewStage reviewStage) {
        this.state = state;
        this.reviewStage = reviewStage;
    }
}
