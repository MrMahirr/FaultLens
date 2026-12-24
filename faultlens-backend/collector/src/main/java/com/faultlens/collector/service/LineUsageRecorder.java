package com.faultlens.collector.service;

import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.tenant.DailyLineQuota;
import com.faultlens.common.tenant.QuotaLines;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Counts the quota lines this instance has delivered per workspace and UTC day (P11 / 22): in memory
 * per event via {@link QuotaLines#of} (every started 4 KB counts as one line), and added to the
 * {@link DailyLineQuota} in batches by {@link #flush()}, instead of one Redis call per event. A batch
 * whose adding fails goes back into the counter, so nothing is lost; one that succeeded is taken out
 * first, so nothing is counted twice. The day is part of the key: a backlog that built up while
 * Redis was down is added to the day it was delivered on, and dropped once that counter is gone.
 */
@Slf4j
@Component
class LineUsageRecorder {
    private static final long WARN_EVERY_MS = 60_000;

    private record Day(long workspaceId, LocalDate day) {
    }

    private final DailyLineQuota quota;
    private final Clock clock;
    private final Map<Day, AtomicLong> pending = new ConcurrentHashMap<>();
    private final AtomicLong lastWarningAt = new AtomicLong(Long.MIN_VALUE);

    @Autowired
    LineUsageRecorder(DailyLineQuota quota) {
        this(quota, Clock.systemUTC());
    }

    LineUsageRecorder(DailyLineQuota quota, Clock clock) {
        this.quota = quota;
        this.clock = clock;
    }

    /** Counts one delivered event by {@link QuotaLines#of} (every started 4 KB counts as one line). */
    void count(Long workspaceId, LogEventDto event) {
        if (workspaceId != null) {
            pending.computeIfAbsent(new Day(workspaceId, today()), key -> new AtomicLong())
                    .addAndGet(QuotaLines.of(event));
        }
    }

    /**
     * Adds the counted lines to the quota; what cannot be added stays for the next call. Stops at the
     * first failure: with Redis down every further add would wait for its timeout too.
     */
    void flush() {
        LocalDate oldest = today().minusDays(DailyLineQuota.RETENTION.toDays());
        for (Day key : List.copyOf(pending.keySet())) {
            AtomicLong counter = pending.get(key);
            long lines = counter == null ? 0 : counter.getAndSet(0);
            if (key.day().isBefore(oldest)) {
                pending.remove(key, counter);
                if (lines > 0) {
                    log.warn("Dropping {} delivered lines of workspace {} from {}: too old to be counted", lines,
                            key.workspaceId(), key.day());
                }
                continue;
            }
            if (lines == 0) {
                if (key.day().isBefore(today())) {
                    pending.remove(key, counter); // a past day with nothing left
                }
                continue;
            }
            try {
                quota.add(key.workspaceId(), key.day(), lines);
            } catch (RuntimeException ex) {
                counter.addAndGet(lines);
                warn("Delivered lines could not be added to the daily quota; keeping them for the next try", ex);
                return;
            }
        }
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(ZoneOffset.UTC));
    }

    /** The workspaces among {@code workspaceIds} that have used up today's lines; empty when that is unknown. */
    Set<Long> exhaustedAmong(Set<Long> workspaceIds) {
        if (workspaceIds.isEmpty()) {
            return Set.of();
        }
        try {
            return quota.exhausted(workspaceIds);
        } catch (RuntimeException ex) {
            warn("Could not read which workspaces used up their daily lines; stopping no source now", ex);
            return Set.of();
        }
    }

    /** At most once a minute: the flush runs every few seconds, also while Redis is down. */
    private void warn(String message, RuntimeException ex) {
        long now = System.currentTimeMillis();
        long last = lastWarningAt.get();
        if ((last == Long.MIN_VALUE || now - last >= WARN_EVERY_MS) && lastWarningAt.compareAndSet(last, now)) {
            log.warn(message, ex);
        }
    }
}
