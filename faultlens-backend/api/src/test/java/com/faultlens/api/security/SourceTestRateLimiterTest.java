package com.faultlens.api.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.faultlens.common.tenant.TenantContext;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class SourceTestRateLimiterTest {

    @Test
    @SuppressWarnings("unchecked")
    void enforcesPerUserAndProjectLimit() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        Map<String, AtomicLong> counters = new ConcurrentHashMap<>();
        when(ops.increment(anyString())).thenAnswer(inv ->
                counters.computeIfAbsent(inv.getArgument(0), k -> new AtomicLong()).incrementAndGet());

        SourceTestRateLimiter limiter = new SourceTestRateLimiter(redis, 2L);
        CurrentUser alice = new CurrentUser(10L, "alice");
        CurrentUser bob = new CurrentUser(11L, "bob");

        TenantContext.runAs(1L, 100L, () -> {
            assertThatCode(() -> limiter.checkLimit(alice)).doesNotThrowAnyException();
            assertThatCode(() -> limiter.checkLimit(alice)).doesNotThrowAnyException();
            assertThatThrownBy(() -> limiter.checkLimit(alice))
                    .isInstanceOf(RateLimitExceededException.class)
                    .hasFieldOrPropertyWithValue("errorCode", "RATE_LIMITED");
            // Different user in the same project has its own bucket.
            assertThatCode(() -> limiter.checkLimit(bob)).doesNotThrowAnyException();
        });

        // Same user in a different project has its own bucket.
        TenantContext.runAs(1L, 200L, () ->
                assertThatCode(() -> limiter.checkLimit(alice)).doesNotThrowAnyException());

        assertThat(limiter.retryAfterSeconds()).isBetween(1L, 60L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void failsOpenWhenRedisIsUnavailable() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.increment(anyString())).thenThrow(new RuntimeException("redis down"));

        SourceTestRateLimiter limiter = new SourceTestRateLimiter(redis, 1L);
        assertThat(limiter.tryAcquire("10", 100L)).isTrue();
    }
}
