package com.livingdocs.identity;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.livingdocs.identity.exception.OAuthException;
import com.livingdocs.identity.security.OAuthRateLimiter;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;

class OAuthSecurityIntegrationTest {
    @Test
    void redisFailureFailsClosed() {
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList()))
                .thenThrow(new RedisConnectionFailureException("fixture down"));
        assertThatThrownBy(() -> new OAuthRateLimiter(redis).check("127.0.0.1"))
                .isInstanceOfSatisfying(
                        OAuthException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }

    @Test
    void exhaustedLimitIsRejected() {
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList())).thenReturn(31L);
        assertThatThrownBy(() -> new OAuthRateLimiter(redis).check("127.0.0.1"))
                .isInstanceOfSatisfying(
                        OAuthException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
    }
}
