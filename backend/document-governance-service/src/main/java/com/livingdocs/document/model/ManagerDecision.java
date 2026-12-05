package com.livingdocs.document.model;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Immutable domain record of an appended Manager decision row. */
public record ManagerDecision(UUID id, UUID tenantId, UUID versionId, UUID approverId,
                              ManagerDecisionAction decision, String reason, int roundNo,
                              String idempotencyKey, long expectedRevision, long resultingRevision,
                              DocumentState resultingState, ReviewStage resultingStage,
                              List<UUID> evidenceRefs, Instant decidedAt) {
    public ManagerDecision {
        evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
    }
}
