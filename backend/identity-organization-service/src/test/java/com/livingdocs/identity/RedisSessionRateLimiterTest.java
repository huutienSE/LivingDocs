package com.livingdocs.identity;

import com.livingdocs.identity.exception.SessionException;
import com.livingdocs.identity.security.RedisSessionRateLimiter;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RedisSessionRateLimiterTest {
    @Test
    @SuppressWarnings("unchecked")
    void missingOrUnavailableRedisFailsClosed() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        RedisSessionRateLimiter limiter = new RedisSessionRateLimiter(redis);
        assertThatThrownBy(() -> limiter.check("a".repeat(64)))
                .isInstanceOf(SessionException.class)
                .satisfies(ex -> assertThat(((SessionException) ex).getCode()).isEqualTo("SESSION_SECURITY_UNAVAILABLE"));
        assertThatThrownBy(() -> limiter.checkFamily(UUID.randomUUID()))
                .isInstanceOf(SessionException.class)
                .satisfies(ex -> assertThat(((SessionException) ex).getCode()).isEqualTo("SESSION_SECURITY_UNAVAILABLE"));

        when(redis.execute(any(RedisScript.class), anyList()))
                .thenThrow(new RedisConnectionFailureException("test Redis outage"));
        assertThatThrownBy(() -> limiter.check("a".repeat(64)))
                .isInstanceOf(SessionException.class)
                .satisfies(ex -> assertThat(((SessionException) ex).getCode()).isEqualTo("SESSION_SECURITY_UNAVAILABLE"));
    }
}
