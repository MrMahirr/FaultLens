package com.faultlens.common.text;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class LogTimestampsTest {

    @Test
    void replacesNullAndOutOfRangeTimestampsWithNow() {
        Instant before = Instant.now();
        List<Instant> normalized = List.of(
                LogTimestamps.normalize(null),
                LogTimestamps.normalize(Instant.parse("1969-12-31T23:59:59.999999999Z")),
                LogTimestamps.normalize(Instant.ofEpochMilli(Long.MIN_VALUE)),
                LogTimestamps.normalize(Instant.MIN),
                LogTimestamps.normalize(Instant.parse("+10000-01-01T00:00:00Z")),
                LogTimestamps.normalize(Instant.ofEpochMilli(Long.MAX_VALUE)),
                LogTimestamps.normalize(Instant.MAX));
        Instant after = Instant.now();

        for (Instant result : normalized) {
            assertThat(result).isBetween(before, after);
        }
    }

    @Test
    void keepsValidTimestampsIncludingBoundaries() {
        Instant now = Instant.parse("2026-12-23T12:34:56.789Z");
        Instant past = now.minusSeconds(60);
        Instant latest = now.plus(LogTimestamps.MAX_AHEAD);

        assertThat(LogTimestamps.normalize(LogTimestamps.MIN, now)).isSameAs(LogTimestamps.MIN);
        assertThat(LogTimestamps.normalize(past, now)).isSameAs(past);
        assertThat(LogTimestamps.normalize(latest, now)).isSameAs(latest);
    }

    @Test
    void replacesTimestampsMoreThanADayAheadWithNow() {
        Instant now = Instant.parse("2026-12-23T12:34:56.789Z");

        assertThat(LogTimestamps.normalize(now.plus(LogTimestamps.MAX_AHEAD).plusNanos(1), now)).isEqualTo(now);
        assertThat(LogTimestamps.normalize(Instant.parse("9999-12-31T23:59:59Z"), now)).isEqualTo(now);
    }
}
