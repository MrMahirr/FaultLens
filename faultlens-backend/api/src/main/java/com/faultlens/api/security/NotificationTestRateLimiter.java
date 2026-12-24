package com.faultlens.api.security;

import java.security.Principal;
import java.time.Duration;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Rate-limits notification test endpoints ({@code POST /api/v1/settings/notifications/test/*}) per
 * user across all channels together using a Redis hourly counter (P11 / 23).
 *
 * <p>Uses an atomic Lua {@code INCR} + {@code EXPIRE} script (matching {@code AuthRateLimiter})
 * and fails open when Redis is unavailable so degraded environments keep working.
 */
@Slf4j
@Component
public class NotificationTestRateLimiter {
    static final String KEY_PREFIX = "faultlens:notification-test-rate:";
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

    public NotificationTestRateLimiter(
            StringRedisTemplate redis,
            @Value("${faultlens.notifications.test-rate-limit-per-hour:10}") long limitPerHour) {
        this.redis = redis;
        this.limitPerHour = limitPerHour;
    }

    /**
     * Enforces the shared per-user hourly limit across all notification test endpoints.
     *
     * @throws RateLimitExceededException (429 + {@code Retry-After}) when exceeded
     */
    public void checkLimit(Principal principal) {
        if (limitPerHour <= 0) {
            return;
        }
        String userKey = CurrentUser.find(principal)
                .map(user -> Long.toString(user.id()))
                .orElseGet(() -> principal != null && principal.getName() != null
                        ? principal.getName()
                        : "anonymous");
        enforce(KEY_PREFIX + userKey);
    }

    private void enforce(String key) {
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
                        retryAfter, "Too many notification test requests; try again later");
            }
        } catch (RateLimitExceededException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("Notification test rate limiting unavailable (Redis); failing open", ex);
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
