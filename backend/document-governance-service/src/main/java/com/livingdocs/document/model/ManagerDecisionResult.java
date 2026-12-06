package com.livingdocs.document.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Recorded Manager decision outcome, including the acknowledgement retained for an exact replay. */
public record ManagerDecisionResult(UUID documentId, UUID versionId, DocumentState state,
                                    ReviewStage reviewStage, long revision, SourceBinding sourceBinding,
                                    Receipt receipt) {
    public ManagerDecisionResult {
        Objects.requireNonNull(receipt);
    }

    public record Receipt(String outcomeCode, String description) {
        public Receipt {
            Objects.requireNonNull(outcomeCode);
            Objects.requireNonNull(description);
        }

        public static Receipt recorded() {
            var outcome = SuccessCode.MANAGER_DECISION_RECORDED;
            return new Receipt(outcome.getWireCode(), outcome.getDefaultMessage());
        }
    }

    public record SourceBinding(UUID repositoryConnectionId, String targetKind, String targetRef,
                                String headSha, String comparisonSha, String configRevision, Instant capturedAt) {}

    public static ManagerDecisionResult recorded(ManagerDecision decision, DocumentVersion version) {
        var binding = version.repositoryConnectionId() == null ? null
                : new SourceBinding(version.repositoryConnectionId(), version.sourceTargetKind(),
                        version.sourceTargetRef(), version.sourceSha(), version.sourceComparisonSha(),
                        version.sourceConfigRevision(), version.sourceCapturedAt());
        return new ManagerDecisionResult(version.documentId(), decision.versionId(), decision.resultingState(),
                decision.resultingStage(), decision.resultingRevision(), binding, Receipt.recorded());
    }
}
