package com.livingdocs.identity.service.impl;

import com.livingdocs.identity.exception.SessionException;
import com.livingdocs.identity.model.RefreshSessionRecord;
import com.livingdocs.identity.repository.RefreshSessionRepository;
import com.livingdocs.identity.security.RedisSessionRateLimiter;
import com.livingdocs.identity.service.SessionLifecycleService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class SessionLifecycleServiceImpl implements SessionLifecycleService {
    private static final Duration ABSOLUTE_TTL = Duration.ofDays(7);
    private static final Duration IDLE_TTL = Duration.ofDays(1);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final RefreshSessionRepository sessions;
    private final RedisSessionRateLimiter limiter;
    private final TransactionTemplate transactions;

    public SessionLifecycleServiceImpl(RefreshSessionRepository sessions, RedisSessionRateLimiter limiter,
            TransactionTemplate transactions) {
        this.sessions = sessions;
        this.limiter = limiter;
        this.transactions = transactions;
    }

    @Override
    public UUID requireActive(UUID identityId, String refreshToken, String csrfToken) {
        String hash = validatedHash(refreshToken);
        return transactions.execute(status -> {
            var locked = sessions.lockByTokenHash(hash).orElseThrow(SessionException::invalid);
            var row = locked.session();
            Instant now = Instant.now();
            if (!row.identityId().equals(identityId) || !row.currentTokenHash().equals(hash)
                    || row.revokedAt() != null || !row.absoluteExpiresAt().isAfter(now)
                    || !row.idleExpiresAt().isAfter(now) || locked.authnVersion() == null) {
                throw SessionException.invalid();
            }
            if (!constantHashMatch(row.csrfHash(), csrfToken)) {
                throw SessionException.csrf();
            }
            return row.sessionId();
        });
    }

    @Override
    public BrowserSession create(UUID identityId, long authnVersion) {
        String refresh = secret();
        String csrf = secret();
        Instant now = Instant.now();
        transactions.executeWithoutResult(status -> {
            if (!Long.valueOf(authnVersion).equals(sessions.lockActiveIdentity(identityId))) {
                throw SessionException.invalid();
            }
            sessions.create(UUID.randomUUID(), identityId, digest(refresh), digest(csrf),
                    now, now.plus(ABSOLUTE_TTL), now.plus(IDLE_TTL));
        });
        return new BrowserSession(refresh, csrf, ABSOLUTE_TTL.toSeconds());
    }

    @Override
    public RefreshedSession refresh(String refreshToken, String csrfToken) {
        String presentedHash = validatedHash(refreshToken);
        limiter.check(presentedHash);
        String replacement = secret();
        Instant now = Instant.now();
        Result outcome = transactions.execute(status -> {
            var found = sessions.lockByTokenHash(presentedHash).orElse(null);
            if (found == null) return Result.invalid();
            RefreshSessionRecord locked = found.session();
            limiter.checkFamily(locked.sessionId());
            if (!constantHashMatch(locked.csrfHash(), csrfToken)) return Result.csrf();
            if (!locked.currentTokenHash().equals(presentedHash)) {
                sessions.revoke(locked.sessionId(), now);
                return Result.replay();
            }
            if (locked.revokedAt() != null || !locked.absoluteExpiresAt().isAfter(now)
                    || !locked.idleExpiresAt().isAfter(now)) return Result.invalid();
            if (found.authnVersion() == null) {
                sessions.revoke(locked.sessionId(), now);
                return Result.invalid();
            }
            sessions.rotate(locked.sessionId(), presentedHash, digest(replacement), now,
                    min(now.plus(IDLE_TTL), locked.absoluteExpiresAt()));
            return Result.success(locked.identityId(), found.authnVersion(),
                    Duration.between(now, locked.absoluteExpiresAt()).toSeconds());
        });
        if (outcome == null || outcome.kind == Kind.INVALID) throw SessionException.invalid();
        if (outcome.kind == Kind.REPLAY) throw SessionException.replayed();
        if (outcome.kind == Kind.CSRF) throw SessionException.csrf();
        return new RefreshedSession(outcome.identityId, outcome.authnVersion, replacement, outcome.maxAgeSeconds);
    }

    @Override
    public void logout(String refreshToken, String csrfToken) {
        String hash = validatedHash(refreshToken);
        Instant now = Instant.now();
        Result outcome = transactions.execute(status -> {
            RefreshSessionRecord locked = sessions.lockByTokenHash(hash).map(RefreshSessionRepository.LockedSession::session).orElse(null);
            if (locked == null) return Result.invalid();
            if (!constantHashMatch(locked.csrfHash(), csrfToken)) return Result.csrf();
            if (locked.revokedAt() == null && locked.absoluteExpiresAt().isAfter(now)
                    && locked.idleExpiresAt().isAfter(now)) {
                sessions.revoke(locked.sessionId(), now);
            }
            return Result.success(locked.identityId(), 0, 0);
        });
        if (outcome == null || outcome.kind == Kind.INVALID) throw SessionException.invalid();
        if (outcome.kind == Kind.CSRF) throw SessionException.csrf();
    }

    @Scheduled(fixedDelayString = "${livingdocs.security.session.cleanup-delay-ms:86400000}",
            initialDelayString = "${livingdocs.security.session.cleanup-initial-delay-ms:3600000}")
    @Transactional
    public void cleanup() {
        sessions.deleteExpiredBefore(Instant.now().minus(Duration.ofDays(1)));
    }

    private static String validatedHash(String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) throw SessionException.invalid();
        return digest(token);
    }

    private static boolean constantHashMatch(String expected, String token) {
        return token != null && token.matches("[A-Za-z0-9_-]{43}")
                && MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                        digest(token).getBytes(StandardCharsets.US_ASCII));
    }

    private static String digest(String raw) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String secret() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static Instant min(Instant a, Instant b) { return a.isBefore(b) ? a : b; }
    private enum Kind { SUCCESS, INVALID, REPLAY, CSRF }
    private record Result(Kind kind, UUID identityId, long authnVersion, long maxAgeSeconds) {
        private static Result success(UUID id, long epoch, long maxAge) { return new Result(Kind.SUCCESS, id, epoch, maxAge); }
        private static Result invalid() { return new Result(Kind.INVALID, null, 0, 0); }
        private static Result replay() { return new Result(Kind.REPLAY, null, 0, 0); }
        private static Result csrf() { return new Result(Kind.CSRF, null, 0, 0); }
    }
}
