package com.faultlens.api.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.faultlens.common.tenant.TenantContext;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

class AnalysisTriggerRateLimiterTest {

    @Test
    @SuppressWarnings("unchecked")
    void allowsThirtyManualTriggersPerProjectPerHourAndRefusesTheThirtyFirst() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        Map<String, AtomicLong> counters = new ConcurrentHashMap<>();
        when(redis.execute(any(RedisScript.class), anyList(), any())).thenAnswer(inv -> {
            List<String> keys = inv.getArgument(1);
            long count = counters.computeIfAbsent(keys.getFirst(), k -> new AtomicLong()).incrementAndGet();
            return List.of(count, 3500L);
        });

        AnalysisTriggerRateLimiter limiter = new AnalysisTriggerRateLimiter(redis, 30L);

        TenantContext.runAs(1L, 100L, () -> {
            for (int i = 0; i < 30; i++) {
                assertThatCode(limiter::checkLimit).doesNotThrowAnyException();
            }
            assertThatThrownBy(limiter::checkLimit)
                    .isInstanceOf(RateLimitExceededException.class)
                    .hasFieldOrPropertyWithValue("errorCode", "RATE_LIMITED")
                    .hasFieldOrPropertyWithValue("retryAfterSeconds", 3500L);
        });

        // Another project has its own independent hourly quota.
        TenantContext.runAs(1L, 200L, () ->
                assertThatCode(limiter::checkLimit).doesNotThrowAnyException());
    }

    @Test
    @SuppressWarnings("unchecked")
    void failsOpenWhenRedisIsUnavailable() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any()))
                .thenThrow(new RuntimeException("redis down"));

        AnalysisTriggerRateLimiter limiter = new AnalysisTriggerRateLimiter(redis, 30L);
        assertThatCode(() -> limiter.checkLimit(100L)).doesNotThrowAnyException();
    }
}
