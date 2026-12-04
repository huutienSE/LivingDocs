package com.livingdocs.document.model;

import java.time.Instant;
import java.util.UUID;

/** Persisted version and its scope, resolved only through S04-owned tables. */
public record DocumentVersion(UUID id, UUID tenantId, UUID documentId, UUID workspaceId,
                              UUID repositoryConnectionId, String sourceSha,
                              DocumentState state, ReviewStage reviewStage, long revision,
                              String sourceTargetKind, String sourceTargetRef, String sourceConfigRevision,
                              String sourceComparisonSha, Instant sourceCapturedAt,
                              String creatorActorRef, UUID initiatedByIdentityId) {
    public DocumentVersion(UUID id, UUID tenantId, UUID documentId, UUID workspaceId,
                           UUID repositoryConnectionId, String sourceSha,
                           DocumentState state, ReviewStage reviewStage, long revision) {
        this(id, tenantId, documentId, workspaceId, repositoryConnectionId, sourceSha, state, reviewStage,
                revision, null, null, null, null, null, null, null);
    }

    public DocumentVersion(UUID id, UUID tenantId, UUID documentId, UUID workspaceId,
                           UUID repositoryConnectionId, String sourceSha,
                           DocumentState state, ReviewStage reviewStage, long revision,
                           String sourceTargetKind, String sourceTargetRef, String sourceConfigRevision) {
        this(id, tenantId, documentId, workspaceId, repositoryConnectionId, sourceSha, state, reviewStage,
                revision, sourceTargetKind, sourceTargetRef, sourceConfigRevision, null, null, null, null);
    }

    public DocumentVersion reviewed(ReviewAction action) {
        return new DocumentVersion(id, tenantId, documentId, workspaceId, repositoryConnectionId,
                sourceSha, action == ReviewAction.PASS ? DocumentState.IN_REVIEW : DocumentState.DRAFT,
                action == ReviewAction.PASS ? ReviewStage.MANAGER_APPROVAL : null, revision + 1,
                sourceTargetKind, sourceTargetRef, sourceConfigRevision,
                sourceComparisonSha, sourceCapturedAt, creatorActorRef, initiatedByIdentityId);
    }

    public DocumentVersion decided(ManagerDecisionAction action) {
        if (action != ManagerDecisionAction.FINAL_APPROVE) {
            throw new IllegalArgumentException("Unsupported manager decision action in Slice 1: " + action);
        }
        return new DocumentVersion(id, tenantId, documentId, workspaceId, repositoryConnectionId,
                sourceSha, DocumentState.APPROVED, null, revision + 1,
                sourceTargetKind, sourceTargetRef, sourceConfigRevision,
                sourceComparisonSha, sourceCapturedAt, creatorActorRef, initiatedByIdentityId);
    }
}
