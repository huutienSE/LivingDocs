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

    public DocumentVersion withSourceSha(String sha) {
        return new DocumentVersion(id, tenantId, documentId, workspaceId, repositoryConnectionId, sha,
                state, reviewStage, revision, sourceTargetKind, sourceTargetRef, sourceConfigRevision,
                sourceComparisonSha, sourceCapturedAt, creatorActorRef, initiatedByIdentityId);
    }

    public DocumentVersion reviewed(ReviewAction action) {
        return new DocumentVersion(id, tenantId, documentId, workspaceId, repositoryConnectionId,
                sourceSha, action == ReviewAction.PASS ? DocumentState.IN_REVIEW : DocumentState.DRAFT,
                action == ReviewAction.PASS ? ReviewStage.MANAGER_APPROVAL : null, revision + 1,
                sourceTargetKind, sourceTargetRef, sourceConfigRevision,
                sourceComparisonSha, sourceCapturedAt, creatorActorRef, initiatedByIdentityId);
    }

    public DocumentVersion decided(ManagerDecisionAction action) {
        if (action == null) {
            throw new IllegalArgumentException("Manager decision action must not be null.");
        }
        DocumentState nextState = switch (action) {
            case FINAL_APPROVE -> DocumentState.APPROVED;
            case RETURN_TO_STAFF -> DocumentState.IN_REVIEW;
            case RETURN_TO_DEVELOPER -> DocumentState.DRAFT;
            case REJECT -> DocumentState.REJECTED;
        };
        ReviewStage nextStage = action == ManagerDecisionAction.RETURN_TO_STAFF ? ReviewStage.STAFF_REVIEW : null;
        return new DocumentVersion(id, tenantId, documentId, workspaceId, repositoryConnectionId,
                sourceSha, nextState, nextStage, revision + 1,
                sourceTargetKind, sourceTargetRef, sourceConfigRevision,
                sourceComparisonSha, sourceCapturedAt, creatorActorRef, initiatedByIdentityId);
    }
}
