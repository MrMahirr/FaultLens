package com.faultlens.common.text;

import java.time.Duration;
import java.time.Instant;

/**
 * Bounds log timestamps to {@code 1970-01-01T00:00:00Z} through one day after now. The upper bound
 * also serves retention, which deletes only what is older than its cutoff: a row dated far ahead
 * would stay on disk for ever.
 */
public final class LogTimestamps {
    public static final Instant MIN = Instant.EPOCH;
    /** How far ahead of now a sender's clock may be. */
    public static final Duration MAX_AHEAD = Duration.ofDays(1);

    private LogTimestamps() {
    }

    /** Replaces missing or out-of-range timestamps (before 1970 or more than a day ahead) with now. */
    public static Instant normalize(Instant timestamp) {
        return normalize(timestamp, Instant.now());
    }

    /** As {@link #normalize(Instant)}, with the given time as now. */
    public static Instant normalize(Instant timestamp, Instant now) {
        if (timestamp == null || timestamp.isBefore(MIN) || timestamp.isAfter(now.plus(MAX_AHEAD))) {
            return now;
        }
        return timestamp;
    }
}
