package com.faultlens.api.security;

import com.faultlens.common.tenant.TenantContext;
import java.time.Duration;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Rate-limits manual analysis triggers ({@code POST /api/v1/analyses/trigger/{groupId}}) per
 * project across instances using a Redis hourly counter (P11 / 23).
 *
 * <p>Uses an atomic Lua {@code INCR} + {@code EXPIRE} script and fails open when Redis is
 * unavailable, matching the other rate limiters.
 */
@Slf4j
@Component
public class AnalysisTriggerRateLimiter {
    static final String KEY_PREFIX = "faultlens:analysis-trigger-rate:";
    static final Duration WINDOW = Duration.ofHours(1);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> ATOMIC_INCREMENT_WITH_TTL = new DefaultRedisScript<>(
            """
            local count = redis.call('INCR', KEYS[1])
            local ttl = redis.call('TTL', KEYS[1])
            if count == 1 or ttl == -1 then
                redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
                ttl = tonumber(ARGV[1])
            end
            return {count, ttl}
            """,
            List.class);

    private final StringRedisTemplate redis;
    private final long limitPerHour;

    public AnalysisTriggerRateLimiter(
            StringRedisTemplate redis,
            @Value("${faultlens.analyzer.manual-trigger-rate-limit-per-hour-per-project:30}") long limitPerHour) {
        this.redis = redis;
        this.limitPerHour = limitPerHour;
    }

    /**
     * Enforces the hourly per-project limit for the current request's project.
     *
     * @throws RateLimitExceededException (429 + {@code Retry-After}) when exceeded
     */
    public void checkLimit() {
        checkLimit(TenantContext.requireProjectId());
    }

    public void checkLimit(long projectId) {
        if (limitPerHour <= 0) {
            return;
        }
        String key = KEY_PREFIX + projectId;
        try {
            @SuppressWarnings("unchecked")
            List<Object> result = redis.execute(
                    ATOMIC_INCREMENT_WITH_TTL,
                    List.of(key),
                    Long.toString(WINDOW.toSeconds()));
            if (result == null || result.size() < 2) {
                return;
            }
            long count = toLong(result.get(0), 0L);
            long ttl = toLong(result.get(1), WINDOW.toSeconds());
            if (count > limitPerHour) {
                long retryAfter = ttl > 0 ? ttl : WINDOW.toSeconds();
                throw new RateLimitExceededException(
                        retryAfter, "Too many manual analysis requests for this project; try again later");
            }
        } catch (RateLimitExceededException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("Manual analysis rate limiting unavailable (Redis); failing open", ex);
        }
    }

    private static long toLong(Object value, long fallback) {
        if (value instanceof Number num) {
            return num.longValue();
        }
        if (value instanceof String str) {
            try {
                return Long.parseLong(str);
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }
}
