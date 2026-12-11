package com.livingdocs.identity.security;

import com.livingdocs.identity.exception.SessionException;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
public class RedisSessionRateLimiter {
    private static final DefaultRedisScript<Long> SCRIPT = new DefaultRedisScript<>("""
            local total = redis.call('INCR', KEYS[1])
            if total == 1 then redis.call('EXPIRE', KEYS[1], 60) end
            local session = redis.call('INCR', KEYS[2])
            if session == 1 then redis.call('EXPIRE', KEYS[2], 60) end
            if total > 120 or session > 10 then
              return math.max(redis.call('TTL', KEYS[1]), redis.call('TTL', KEYS[2]), 1)
            end
            return 0
            """, Long.class);
    private static final DefaultRedisScript<Long> FAMILY_SCRIPT = new DefaultRedisScript<>("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('EXPIRE', KEYS[1], 60) end
            if count > 10 then return math.max(redis.call('TTL', KEYS[1]), 1) end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;

    public RedisSessionRateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void check(String tokenHash) {
        try {
            Long retry = redis.execute(SCRIPT, List.of("ld:refresh:global", "ld:refresh:token:" + tokenHash));
            if (retry == null) {
                throw SessionException.unavailable();
            }
            if (retry > 0) {
                throw SessionException.limited(retry);
            }
        } catch (DataAccessException ex) {
            throw SessionException.unavailable();
        }
    }

    /** Stable across rotation; a token-hash-only key would reset its budget on every success. */
    public void checkFamily(UUID sessionId) {
        try {
            Long retry = redis.execute(FAMILY_SCRIPT, List.of("ld:refresh:family:" + sessionId));
            if (retry == null) {
                throw SessionException.unavailable();
            }
            if (retry > 0) {
                throw SessionException.limited(retry);
            }
        } catch (DataAccessException ex) {
            throw SessionException.unavailable();
        }
    }
}
