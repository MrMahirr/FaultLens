package com.faultlens.api.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class LoginAttemptLimiterTest {
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> ops = mock(ValueOperations.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final LoginAttemptLimiter limiter = new LoginAttemptLimiter(redis, 5, Duration.ofMinutes(15));

    LoginAttemptLimiterTest() {
        when(redis.opsForValue()).thenReturn(ops);
    }

    @Test
    void keysResolvedAccountsByIdAndUnknownIdentifiersByNormalizedText() {
        assertThat(LoginAttemptLimiter.key(42L, "alice"))
                .isEqualTo("faultlens:login-failures:id:42");
        assertThat(LoginAttemptLimiter.key(42L, "ALICE@EXAMPLE.COM"))
                .isEqualTo("faultlens:login-failures:id:42");
        assertThat(LoginAttemptLimiter.key(null, "  Ghost@Example.COM "))
                .isEqualTo("faultlens:login-failures:ident:ghost@example.com");
        // An unknown identifier shaped like an account key cannot collide with a real account.
        assertThat(LoginAttemptLimiter.key(null, "id:42"))
                .isEqualTo("faultlens:login-failures:ident:id:42")
                .isNotEqualTo(LoginAttemptLimiter.key(42L, "alice"));
    }

    @Test
    void setsExpiryOnFirstFailureOnlyAndLocksAtThreshold() {
        String key = "faultlens:login-failures:id:7";
        when(ops.increment(key)).thenReturn(1L, 2L);

        limiter.recordFailure(7L, "alice");
        limiter.recordFailure(7L, "alice@example.com");

        verify(redis).expire(key, Duration.ofMinutes(15));

        when(ops.get(key)).thenReturn("4");
        assertThat(limiter.isLocked(7L, "alice")).isFalse();

        when(ops.get(key)).thenReturn("5");
        assertThat(limiter.isLocked(7L, "alice@example.com")).isTrue();

        limiter.reset(7L, "alice");
        verify(redis).delete(key);
    }

    @Test
    void failsOpenWhenRedisIsUnavailable() {
        when(ops.get("faultlens:login-failures:ident:ghost")).thenThrow(new RuntimeException("redis down"));
        when(ops.increment("faultlens:login-failures:ident:ghost")).thenThrow(new RuntimeException("redis down"));

        assertThat(limiter.isLocked(null, "ghost")).isFalse();
        limiter.recordFailure(null, "ghost");
        verify(redis, never()).expire("faultlens:login-failures:ident:ghost", Duration.ofMinutes(15));
    }
}
