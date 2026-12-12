package com.livingdocs.document.model;

import java.time.Instant;
import java.util.UUID;

public record RevalidationResult(UUID revalidationId, UUID documentVersionId, RevalidationStage priorStage,
        DocumentState resultingState, ReviewStage resultingReviewStage, String outcome, String evidenceStatus,
        String evaluatedHeadSha, long revision, Instant checkedAt) {}
