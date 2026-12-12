package com.livingdocs.document.model;

import java.util.UUID;

public record DocumentCandidateOperation(UUID operationId, UUID draftVersionId, UUID publishedVersionId,
                                         String idempotencyKey, String fingerprint, String confidenceBand) {
    public record Scope(UUID tenantId, UUID workspaceId, UUID repositoryConnectionId) {}
}
