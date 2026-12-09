package com.livingdocs.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import lombok.Getter;

/** Verified S01 API-038 + API-039 authorization decision for REPOSITORY_CONNECT (D02). */
@Getter
public final class S01RepositoryConnectAuthorization {
    private final UUID actorIdentityId;
    private final UUID tenantId;
    private final UUID workspaceId;
    private final long authzRevision;
    private final UUID decisionId;
    private final Instant evaluatedAt;

    public S01RepositoryConnectAuthorization(UUID actorIdentityId, UUID tenantId, UUID workspaceId,
                                             long authzRevision, UUID decisionId, Instant evaluatedAt) {
        this.actorIdentityId = Objects.requireNonNull(actorIdentityId, "actorIdentityId");
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId");
        this.workspaceId = Objects.requireNonNull(workspaceId, "workspaceId");
        this.authzRevision = authzRevision;
        this.decisionId = Objects.requireNonNull(decisionId, "decisionId");
        this.evaluatedAt = Objects.requireNonNull(evaluatedAt, "evaluatedAt");
    }
}
