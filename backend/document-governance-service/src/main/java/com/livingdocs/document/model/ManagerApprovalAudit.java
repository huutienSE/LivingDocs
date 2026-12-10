package com.livingdocs.document.model;

import java.time.Instant;
import java.util.UUID;

/** Immutable audit payload for an API-124 Manager decision. */
public record ManagerApprovalAudit(UUID id, DocumentVersion before, DocumentVersion after,
                                   UUID actorId, ManagerDecision decision, String correlationId,
                                   Instant occurredAt, SourceReviewValidation sourceValidation,
                                   AuthorizationDecision authorization, UUID contentRevisionId) {}
