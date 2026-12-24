package com.faultlens.api.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

class NotificationTestRateLimiterTest {

    @Test
    @SuppressWarnings("unchecked")
    void allowsTenCallsPerUserPerHourAndRefusesTheEleventhWithRetryAfter() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        Map<String, AtomicLong> counters = new ConcurrentHashMap<>();
        when(redis.execute(any(RedisScript.class), anyList(), any())).thenAnswer(inv -> {
            List<String> keys = inv.getArgument(1);
            long count = counters.computeIfAbsent(keys.getFirst(), k -> new AtomicLong()).incrementAndGet();
            return List.of(count, 3540L);
        });

        NotificationTestRateLimiter limiter = new NotificationTestRateLimiter(redis, 10L);
        CurrentUser alice = new CurrentUser(10L, "alice");
        CurrentUser bob = new CurrentUser(11L, "bob");

        for (int i = 0; i < 10; i++) {
            assertThatCode(() -> limiter.checkLimit(alice)).doesNotThrowAnyException();
        }
        assertThatThrownBy(() -> limiter.checkLimit(alice))
                .isInstanceOf(RateLimitExceededException.class)
                .hasFieldOrPropertyWithValue("errorCode", "RATE_LIMITED")
                .hasFieldOrPropertyWithValue("retryAfterSeconds", 3540L);

        // Another user has their own independent budget.
        assertThatCode(() -> limiter.checkLimit(bob)).doesNotThrowAnyException();
    }

    @Test
    @SuppressWarnings("unchecked")
    void failsOpenWhenRedisIsUnavailable() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any()))
                .thenThrow(new RuntimeException("redis down"));

        NotificationTestRateLimiter limiter = new NotificationTestRateLimiter(redis, 10L);
        assertThatCode(() -> limiter.checkLimit(new CurrentUser(10L, "alice"))).doesNotThrowAnyException();
    }
}
