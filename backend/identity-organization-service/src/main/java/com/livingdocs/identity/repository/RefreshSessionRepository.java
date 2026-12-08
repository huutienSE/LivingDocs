package com.livingdocs.identity.repository;

import com.livingdocs.identity.model.RefreshSessionRecord;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface RefreshSessionRepository {
    void create(UUID sessionId, UUID identityId, String tokenHash, String csrfHash,
            Instant now, Instant absoluteExpiresAt, Instant idleExpiresAt);

    /** Must be called inside the same transaction as rotate or revoke. */
    Optional<RefreshSessionRecord> lockByTokenHash(String tokenHash);

    boolean isIdentityActive(UUID identityId);

    void rotate(UUID sessionId, String oldHash, String newHash, Instant now, Instant idleExpiresAt);

    void revoke(UUID sessionId, Instant now);

    int deleteExpiredBefore(Instant cutoff);
}
