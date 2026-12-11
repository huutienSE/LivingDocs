package com.livingdocs.identity.security;

import com.livingdocs.identity.exception.OAuthException;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;

import java.util.List;

public class OAuthRateLimiter {
    private final StringRedisTemplate redis;
    private static final DefaultRedisScript<Long> SCRIPT =
            new DefaultRedisScript<>(
                    "local n=redis.call('INCR',KEYS[1]);if n==1 then"
                            + " redis.call('EXPIRE',KEYS[1],600) end;return n",
                    Long.class);

    public OAuthRateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void check(String remote) {
        Long n;
        try {
            n = redis.execute(SCRIPT, List.of("s01:oauth:start:" + OAuthContextCodec.hash(remote)));
        } catch (Exception e) {
            throw new OAuthException(HttpStatus.SERVICE_UNAVAILABLE, "OAUTH_SECURITY_UNAVAILABLE");
        }
        if (n == null)
            throw new OAuthException(HttpStatus.SERVICE_UNAVAILABLE, "OAUTH_SECURITY_UNAVAILABLE");
        if (n > 30) throw new OAuthException(HttpStatus.TOO_MANY_REQUESTS, "OAUTH_RATE_LIMITED");
    }
}
