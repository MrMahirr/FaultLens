package com.faultlens.api.security;

import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Rate-limits source connection test endpoints ({@code POST /api/v1/sources/test-config} and
 * {@code POST /api/v1/sources/{id}/test}) per user and project across instances using a Redis
 * per-minute counter, matching {@link ApiKeyRateLimiter}.
 *
 * <p>Fails open when Redis is unavailable so single-instance or degraded environments keep working.
 */
@Slf4j
@Component
public class SourceTestRateLimiter {
    static final String KEY_PREFIX = "faultlens:source-test-rate:";
    static final Duration WINDOW = Duration.ofMinutes(1);

    private final StringRedisTemplate redis;
    private final long limitPerMinute;

    public SourceTestRateLimiter(
            StringRedisTemplate redis,
            @Value("${faultlens.sources.test-rate-limit-per-minute:20}") long limitPerMinute) {
        this.redis = redis;
        this.limitPerMinute = limitPerMinute;
    }

    /**
     * Enforces the per-user, per-project rate limit for the current request.
     *
     * @throws RateLimitExceededException when the caller has exceeded the per-minute limit
     */
    public void checkLimit(Principal principal) {
        String userKey = CurrentUser.find(principal)
                .map(user -> Long.toString(user.id()))
                .orElseGet(() -> principal != null && principal.getName() != null
                        ? principal.getName()
                        : "anonymous");
        TenantScope scope = TenantContext.current();
        long projectId = scope != null && scope.projectId() != null ? scope.projectId() : 0L;
        if (!tryAcquire(userKey, projectId)) {
            throw new RateLimitExceededException(
                    retryAfterSeconds(), "Too many connection test requests; try again later");
        }
    }

    /** Counts one test request; returns false when over the per-minute limit for user + project. */
    public boolean tryAcquire(String userKey, long projectId) {
        if (limitPerMinute <= 0) {
            return true;
        }
        long bucket = Instant.now().getEpochSecond() / WINDOW.toSeconds();
        String key = KEY_PREFIX + userKey + ":" + projectId + ":" + bucket;
        try {
            Long count = redis.opsForValue().increment(key);
            if (count != null && count == 1L) {
                redis.expire(key, WINDOW.multipliedBy(2));
            }
            return count == null || count <= limitPerMinute;
        } catch (RuntimeException ex) {
            log.warn("Source test rate limiting unavailable (Redis)", ex);
            return true;
        }
    }

    /** Seconds remaining in the current 1-minute window (for {@code Retry-After}). */
    public long retryAfterSeconds() {
        long window = WINDOW.toSeconds();
        return window - Instant.now().getEpochSecond() % window;
    }
}
