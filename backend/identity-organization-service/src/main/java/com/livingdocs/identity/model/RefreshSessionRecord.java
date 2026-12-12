package com.livingdocs.identity.model;

import java.time.Instant;
import java.util.UUID;

/** Internal locked snapshot; refresh and CSRF secrets are never stored here. */
public record RefreshSessionRecord(UUID sessionId, UUID identityId, String currentTokenHash,
        String csrfHash, Instant absoluteExpiresAt, Instant idleExpiresAt, Instant revokedAt) {
}
