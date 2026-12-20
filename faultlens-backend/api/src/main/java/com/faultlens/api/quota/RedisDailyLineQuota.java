package com.faultlens.api.quota;

import com.faultlens.common.tenant.DailyLineQuota;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * {@link DailyLineQuota} in Redis: one counter per workspace and UTC day, which expires after three
 * days. Checking and counting happen in one Lua script, so parallel requests (on any instance) can
 * never pass the limit together. Fails open like {@link com.faultlens.api.security.ApiKeyRateLimiter}:
 * without Redis (or without the limits) logs are accepted; the warning is logged at most once a minute.
 */
@Slf4j
@Component
public class RedisDailyLineQuota implements DailyLineQuota {
    static final String KEY_PREFIX = "faultlens:quota-lines:";
    /** Set when a request was refused, for the notices; it does not count as used ({@code exhausted} ignores it). */
    static final String REFUSED_PREFIX = "faultlens:quota-refused:";
    static final Duration TTL = RETENTION;
    private static final long WARN_EVERY_MS = 60_000;

    /**
     * KEYS[1] counter, KEYS[2] refusal mark; ARGV: lines, limit (-1 = none), ttl seconds. Returns 1 when
     * counted, 0 when refused (and marks the refusal for the rest of the day).
     */
    private static final DefaultRedisScript<Long> RESERVE = new DefaultRedisScript<>("""
            local used = tonumber(redis.call('GET', KEYS[1]) or '0')
            local lines = tonumber(ARGV[1])
            local limit = tonumber(ARGV[2])
            if limit >= 0 and used + lines > limit then
              redis.call('SET', KEYS[2], 1, 'EX', ARGV[3])
              return 0
            end
            redis.call('INCRBY', KEYS[1], lines)
            redis.call('EXPIRE', KEYS[1], ARGV[3])
            return 1
            """, Long.class);
    /** KEYS[1] counter; ARGV: lines. Subtracts without going below 0 and keeps the expiry. */
    private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>("""
            local used = redis.call('GET', KEYS[1])
            if not used then return 0 end
            local left = tonumber(used) - tonumber(ARGV[1])
            if left < 0 then left = 0 end
            redis.call('SET', KEYS[1], left, 'KEEPTTL')
            return 1
            """, Long.class);

    /** KEYS[1] counter; ARGV: lines, ttl seconds. Counting and expiry are one step, so a failure leaves nothing half done. */
    private static final DefaultRedisScript<Long> ADD = new DefaultRedisScript<>("""
            redis.call('INCRBY', KEYS[1], ARGV[1])
            redis.call('EXPIRE', KEYS[1], ARGV[2])
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;
    private final QuotaService quota;
    private final Clock clock;
    private final AtomicLong lastWarningAt = new AtomicLong(Long.MIN_VALUE);

    @Autowired
    public RedisDailyLineQuota(StringRedisTemplate redis, QuotaService quota) {
        this(redis, quota, Clock.systemUTC());
    }

    public RedisDailyLineQuota(StringRedisTemplate redis, QuotaService quota, Clock clock) {
        this.redis = redis;
        this.quota = quota;
        this.clock = clock;
    }

    @Override
    public Reservation reserve(long workspaceId, long lines) {
        LocalDate day = today();
        long retryAfter = secondsToMidnight();
        try {
            long limit = quota.limitsOf(workspaceId).map(WorkspaceLimits::dailyLines).orElse(-1L);
            Long counted = redis.execute(RESERVE, List.of(key(workspaceId, day), refusedKey(workspaceId, day)),
                    Long.toString(lines), Long.toString(limit), Long.toString(TTL.toSeconds()));
            boolean accepted = counted != null && counted == 1L;
            return new Reservation(accepted, workspaceId, lines, accepted ? day : null, retryAfter);
        } catch (RuntimeException ex) {
            warn("The daily line quota could not be checked; accepting the logs", ex);
            return new Reservation(true, workspaceId, lines, null, retryAfter);
        }
    }

    @Override
    public void release(Reservation reservation) {
        if (reservation.day() == null) {
            return;
        }
        try {
            redis.execute(RELEASE, List.of(key(reservation.workspaceId(), reservation.day())),
                    Long.toString(reservation.lines()));
        } catch (RuntimeException ex) {
            warn("Reserved log lines could not be given back", ex);
        }
    }

    @Override
    public void add(long workspaceId, LocalDate day, long lines) {
        redis.execute(ADD, List.of(key(workspaceId, day)), Long.toString(lines), Long.toString(TTL.toSeconds()));
    }

    /** Lines delivered today. */
    public void add(long workspaceId, long lines) {
        add(workspaceId, today(), lines);
    }

    @Override
    public Set<Long> exhausted(Set<Long> workspaceIds) {
        if (workspaceIds.isEmpty()) {
            return Set.of();
        }
        try {
            LocalDate day = today();
            List<Long> ids = new ArrayList<>(workspaceIds);
            List<String> counts = redis.opsForValue().multiGet(ids.stream().map(id -> key(id, day)).toList());
            if (counts == null) {
                return Set.of();
            }
            Map<Long, Long> counted = new HashMap<>();
            for (int i = 0; i < ids.size(); i++) {
                if (counts.get(i) != null) {
                    counted.put(ids.get(i), Long.parseLong(counts.get(i)));
                }
            }
            if (counted.isEmpty()) {
                return Set.of(); // no limit is read when nothing was counted
            }
            Map<Long, Long> limits = quota.dailyLineLimits(); // one query for all workspaces
            Set<Long> used = new HashSet<>();
            counted.forEach((id, lines) -> {
                Long limit = limits.get(id);
                if (limit != null && lines >= limit) {
                    used.add(id);
                }
            });
            return used;
        } catch (RuntimeException ex) {
            warn("Exhausted daily line quotas could not be determined; no source is stopped", ex);
            return Set.of();
        }
    }

    @Override
    public OptionalLong used(long workspaceId) {
        try {
            String count = redis.opsForValue().get(key(workspaceId, today()));
            return OptionalLong.of(count == null ? 0 : Long.parseLong(count));
        } catch (RuntimeException ex) {
            warn("The used daily lines could not be read", ex);
            return OptionalLong.empty();
        }
    }

    @Override
    public Map<Long, LineUsage> usageToday(Set<Long> workspaceIds) {
        if (workspaceIds.isEmpty()) {
            return Map.of();
        }
        try {
            LocalDate day = today();
            List<Long> ids = new ArrayList<>(workspaceIds);
            List<String> keys = new ArrayList<>(ids.size() * 2);
            ids.forEach(id -> keys.add(key(id, day)));
            ids.forEach(id -> keys.add(refusedKey(id, day)));
            List<String> values = redis.opsForValue().multiGet(keys);
            if (values == null) {
                return Map.of();
            }
            Map<Long, LineUsage> usage = new HashMap<>();
            for (int i = 0; i < ids.size(); i++) {
                String lines = values.get(i);
                boolean refused = values.get(ids.size() + i) != null;
                if (lines != null || refused) {
                    usage.put(ids.get(i), new LineUsage(lines == null ? 0 : Long.parseLong(lines), refused));
                }
            }
            return usage;
        } catch (RuntimeException ex) {
            warn("The daily line usage could not be read; no notice is sent", ex);
            return Map.of();
        }
    }

    static String key(long workspaceId, LocalDate day) {
        return KEY_PREFIX + workspaceId + ":" + day;
    }

    static String refusedKey(long workspaceId, LocalDate day) {
        return REFUSED_PREFIX + workspaceId + ":" + day;
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(ZoneOffset.UTC));
    }

    private long secondsToMidnight() {
        long now = clock.instant().getEpochSecond();
        return Math.max(1, 86_400 - Math.floorMod(now, 86_400L));
    }

    private void warn(String message, RuntimeException ex) {
        long now = clock.millis();
        long last = lastWarningAt.get();
        if ((last == Long.MIN_VALUE || now - last >= WARN_EVERY_MS) && lastWarningAt.compareAndSet(last, now)) {
            log.warn(message, ex);
        }
    }
}
