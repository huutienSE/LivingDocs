package com.livingdocs.identity.repository;

import com.livingdocs.identity.model.RefreshSessionRecord;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface RefreshSessionRepository {
    void create(UUID sessionId, UUID identityId, String tokenHash, String csrfHash,
            Instant now, Instant absoluteExpiresAt, Instant idleExpiresAt);

    record LockedSession(RefreshSessionRecord session, Long authnVersion) {}

    /** Locks Identity before the session row, in the same transaction as rotation. */
    Optional<LockedSession> lockByTokenHash(String tokenHash);

    Long lockActiveIdentity(UUID identityId);

    void rotate(UUID sessionId, String oldHash, String newHash, Instant now, Instant idleExpiresAt);

    void revoke(UUID sessionId, Instant now);

    int deleteExpiredBefore(Instant cutoff);
}
