package com.faultlens.collector.service;

import com.faultlens.common.tenant.DailyLineQuota;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Counts the lines this instance has delivered per workspace (P11 / 22): in memory per event, and added
 * to the {@link DailyLineQuota} in batches by {@link #flush()}, instead of one Redis call per line.
 * A batch whose adding fails goes back into the counter, so nothing is lost; one that succeeded is
 * taken out first, so nothing is counted twice.
 */
@Slf4j
@Component
class LineUsageRecorder {
    private static final long WARN_EVERY_MS = 60_000;

    private final DailyLineQuota quota;
    private final Map<Long, AtomicLong> pending = new ConcurrentHashMap<>();
    private final AtomicLong lastWarningAt = new AtomicLong(Long.MIN_VALUE);

    LineUsageRecorder(DailyLineQuota quota) {
        this.quota = quota;
    }

    /** One delivered event (a multi-line event is one line). */
    void count(Long workspaceId) {
        if (workspaceId != null) {
            pending.computeIfAbsent(workspaceId, id -> new AtomicLong()).incrementAndGet();
        }
    }

    /** Adds the counted lines to the quota; what cannot be added stays for the next call. */
    void flush() {
        for (Long workspaceId : List.copyOf(pending.keySet())) {
            AtomicLong counter = pending.get(workspaceId);
            long lines = counter == null ? 0 : counter.getAndSet(0);
            if (lines == 0) {
                continue;
            }
            try {
                quota.add(workspaceId, lines);
            } catch (RuntimeException ex) {
                counter.addAndGet(lines);
                warn("Delivered lines could not be added to the daily quota; keeping them for the next try", ex);
            }
        }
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
