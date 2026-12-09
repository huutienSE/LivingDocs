package com.livingdocs.identity.repository;

import com.livingdocs.identity.model.RefreshSessionRecord;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class JdbcRefreshSessionRepository implements RefreshSessionRepository {
    private final JdbcTemplate jdbc;

    @Override
    public void create(UUID sessionId, UUID identityId, String tokenHash, String csrfHash,
            Instant now, Instant absoluteExpiresAt, Instant idleExpiresAt) {
        jdbc.update("""
                INSERT INTO identity.refresh_sessions
                (session_id, identity_id, current_token_hash, csrf_hash, created_at, last_used_at,
                 absolute_expires_at, idle_expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, sessionId, identityId, tokenHash, csrfHash, Timestamp.from(now), Timestamp.from(now),
                Timestamp.from(absoluteExpiresAt), Timestamp.from(idleExpiresAt));
    }

    @Override
    public Optional<RefreshSessionRecord> lockByTokenHash(String tokenHash) {
        var ids = jdbc.queryForList("""
                SELECT session_id FROM identity.refresh_sessions WHERE current_token_hash = ?
                UNION
                SELECT session_id FROM identity.refresh_token_history WHERE token_hash = ?
                """, UUID.class, tokenHash, tokenHash);
        if (ids.isEmpty()) {
            return Optional.empty();
        }
        var sessions = jdbc.query("""
                SELECT session_id, identity_id, current_token_hash, csrf_hash,
                       absolute_expires_at, idle_expires_at, revoked_at
                FROM identity.refresh_sessions WHERE session_id = ? FOR UPDATE
                """, (rs, row) -> new RefreshSessionRecord(
                rs.getObject("session_id", UUID.class), rs.getObject("identity_id", UUID.class),
                rs.getString("current_token_hash").trim(), rs.getString("csrf_hash").trim(),
                rs.getTimestamp("absolute_expires_at").toInstant(),
                rs.getTimestamp("idle_expires_at").toInstant(),
                rs.getTimestamp("revoked_at") == null ? null : rs.getTimestamp("revoked_at").toInstant()), ids.getFirst());
        return sessions.stream().findFirst();
    }

    @Override
    public boolean isIdentityActive(UUID identityId) {
        Boolean active = jdbc.queryForObject(
                "SELECT status = 'ACTIVE' FROM identity.identities WHERE identity_id = ?",
                Boolean.class, identityId);
        return Boolean.TRUE.equals(active);
    }

    @Override
    public void rotate(UUID sessionId, String oldHash, String newHash, Instant now, Instant idleExpiresAt) {
        jdbc.update("INSERT INTO identity.refresh_token_history(token_hash, session_id, spent_at) VALUES (?, ?, ?)",
                oldHash, sessionId, Timestamp.from(now));
        jdbc.update("""
                UPDATE identity.refresh_sessions SET current_token_hash = ?, last_used_at = ?,
                       idle_expires_at = ?, rotation_count = rotation_count + 1
                WHERE session_id = ?
                """, newHash, Timestamp.from(now), Timestamp.from(idleExpiresAt), sessionId);
    }

    @Override
    public void revoke(UUID sessionId, Instant now) {
        jdbc.update("UPDATE identity.refresh_sessions SET revoked_at = COALESCE(revoked_at, ?) WHERE session_id = ?",
                Timestamp.from(now), sessionId);
    }

    @Override
    public int deleteExpiredBefore(Instant cutoff) {
        return jdbc.update("DELETE FROM identity.refresh_sessions WHERE absolute_expires_at < ?", Timestamp.from(cutoff));
    }
}
