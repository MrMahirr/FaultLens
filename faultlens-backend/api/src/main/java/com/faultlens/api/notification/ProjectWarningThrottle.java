package com.faultlens.api.notification;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Throttles a per-project warning log to at most once per interval (default one hour), keeping a
 * bounded map so deleted projects do not accumulate indefinitely.
 */
public final class ProjectWarningThrottle {
    private static final Duration DEFAULT_INTERVAL = Duration.ofHours(1);
    private static final int MAX_ENTRIES = 10_000;

    private final Clock clock;
    private final Duration interval;
    private final Map<Long, Instant> lastByProject = new ConcurrentHashMap<>();

    public ProjectWarningThrottle() {
        this(Clock.systemUTC(), DEFAULT_INTERVAL);
    }

    public ProjectWarningThrottle(Clock clock) {
        this(clock, DEFAULT_INTERVAL);
    }

    public ProjectWarningThrottle(Clock clock, Duration interval) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.interval = Objects.requireNonNull(interval, "interval");
    }

    /** Returns true if a warning for {@code projectId} has not been emitted within the interval. */
    public boolean shouldLog(long projectId) {
        Instant now = clock.instant();
        Instant cutoff = now.minus(interval);
        if (lastByProject.size() > MAX_ENTRIES) {
            lastByProject.entrySet().removeIf(entry -> !entry.getValue().isAfter(cutoff));
        }
        AtomicBoolean emit = new AtomicBoolean(false);
        lastByProject.compute(projectId, (id, previous) -> {
            if (previous == null || !previous.isAfter(cutoff)) {
                emit.set(true);
                return now;
            }
            return previous;
        });
        return emit.get();
    }
}
