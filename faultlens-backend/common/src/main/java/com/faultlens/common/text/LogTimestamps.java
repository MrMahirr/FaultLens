package com.faultlens.common.text;

import java.time.Instant;

/**
 * Bounds log timestamps to the PostgreSQL-safe range {@code 1970-01-01T00:00:00Z} through
 * {@code 9999-12-31T23:59:59.999999999Z}.
 */
public final class LogTimestamps {
    public static final Instant MIN = Instant.EPOCH;
    public static final Instant MAX = Instant.parse("9999-12-31T23:59:59.999999999Z");

    private LogTimestamps() {
    }

    /** Replaces missing or out-of-range timestamps (before 1970 or after 9999) with now. */
    public static Instant normalize(Instant timestamp) {
        if (timestamp == null || timestamp.isBefore(MIN) || timestamp.isAfter(MAX)) {
            return Instant.now();
        }
        return timestamp;
    }
}
