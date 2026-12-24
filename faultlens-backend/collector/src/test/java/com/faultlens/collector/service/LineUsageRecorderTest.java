package com.faultlens.collector.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.tenant.DailyLineQuota;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LineUsageRecorderTest {
    private final DailyLineQuota quota = mock(DailyLineQuota.class);
    private static final LocalDate DAY = LocalDate.of(2026, 3, 10);
    private final Clock clock = Clock.fixed(Instant.parse("2026-03-10T12:00:00Z"), ZoneOffset.UTC);
    private final LineUsageRecorder usage = new LineUsageRecorder(quota, clock);

    private static LogEventDto smallEvent() {
        return LogEventDto.builder().rawLine("short").build();
    }

    @Test
    void addsTheCountsPerWorkspaceOnceAndThenNothing() {
        usage.count(1L, smallEvent());
        usage.count(1L, smallEvent());
        usage.count(2L, smallEvent());
        usage.count(null, smallEvent());

        usage.flush();
        usage.flush();

        verify(quota).add(1L, DAY, 2);
        verify(quota).add(2L, DAY, 1);
        verify(quota, times(2)).add(anyLong(), any(), anyLong());
    }

    @Test
    void countsLargeEventsByEveryStarted4KbIncludingLabels() {
        LogEventDto large = LogEventDto.builder().rawLine("x".repeat(9_000)).build(); // 3 lines
        LogEventDto withLabels = LogEventDto.builder()
                .message("x".repeat(4_000))
                .labels(Map.of("k".repeat(40), "v".repeat(57))) // 4097 bytes -> 2 lines
                .build();

        usage.count(1L, large);
        usage.count(1L, withLabels);
        usage.count(1L, null); // null-safe -> 1 line
        usage.flush();

        verify(quota).add(1L, DAY, 6);
    }

    @Test
    void countsOfAFailedAddAreKeptAndAddedOnceNotTwice() {
        usage.count(1L, smallEvent());
        usage.count(1L, smallEvent());
        doThrow(new IllegalStateException("redis down")).when(quota).add(1L, DAY, 2);
        usage.flush();

        usage.count(1L, smallEvent()); // arrives while the add is failing
        doNothing().when(quota).add(1L, DAY, 3);
        usage.flush();
        usage.flush();

        verify(quota).add(1L, DAY, 3);
        verify(quota, times(2)).add(anyLong(), any(), anyLong());
    }

    @Test
    void multiLineCountIsKeptWhenFlushFails() {
        LogEventDto large = LogEventDto.builder().rawLine("x".repeat(5_000)).build(); // 2 lines
        usage.count(1L, large);
        doThrow(new IllegalStateException("redis down")).when(quota).add(1L, DAY, 2);
        usage.flush();

        doNothing().when(quota).add(1L, DAY, 2);
        usage.flush();
        usage.flush();

        verify(quota, times(2)).add(1L, DAY, 2);
    }

    @Test
    void anUnreadableQuotaMeansNothingIsExhausted() {
        when(quota.exhausted(Set.of(1L))).thenThrow(new IllegalStateException("redis down"));

        assertThat(usage.exhaustedAmong(Set.of(1L))).isEmpty();
        assertThat(usage.exhaustedAmong(Set.of())).isEmpty();
        verify(quota, never()).exhausted(Set.of());
    }

    @Test
    void theFlushStopsAtTheFirstFailureAndKeepsTheRest() {
        usage.count(1L, smallEvent());
        usage.count(2L, smallEvent());
        doThrow(new IllegalStateException("redis timeout")).when(quota).add(anyLong(), any(), anyLong());

        usage.flush();

        verify(quota, times(1)).add(anyLong(), any(), anyLong()); // not one timeout per workspace
        doNothing().when(quota).add(anyLong(), any(), anyLong());
        usage.flush();
        verify(quota, times(3)).add(anyLong(), any(), anyLong()); // both are added now
    }

    @Test
    void aBacklogIsAddedToTheDayItWasDeliveredOnNotToTheNewDay() {
        long[] now = {Instant.parse("2026-03-10T23:59:00Z").toEpochMilli()};
        Clock moving = new Clock() {
            public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(java.time.ZoneId zone) { return this; }
            public Instant instant() { return Instant.ofEpochMilli(now[0]); }
        };
        LineUsageRecorder recorder = new LineUsageRecorder(quota, moving);
        recorder.count(1L, smallEvent());
        doThrow(new IllegalStateException("down")).when(quota).add(anyLong(), any(), anyLong());
        recorder.flush();
        now[0] = Instant.parse("2026-03-11T00:00:30Z").toEpochMilli();
        recorder.count(1L, smallEvent());
        doNothing().when(quota).add(anyLong(), any(), anyLong());

        recorder.flush();

        verify(quota, times(2)).add(1L, DAY, 1); // the failed try and the one that worked
        verify(quota).add(1L, DAY.plusDays(1), 1);
    }

    @Test
    void aBacklogOlderThanTheCountersLifeIsDropped() {
        long[] now = {Instant.parse("2026-03-10T12:00:00Z").toEpochMilli()};
        Clock moving = new Clock() {
            public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(java.time.ZoneId zone) { return this; }
            public Instant instant() { return Instant.ofEpochMilli(now[0]); }
        };
        LineUsageRecorder recorder = new LineUsageRecorder(quota, moving);
        recorder.count(1L, smallEvent());
        now[0] = Instant.parse("2026-03-14T00:00:01Z").toEpochMilli();

        recorder.flush();

        verify(quota, never()).add(anyLong(), any(), anyLong());
    }
}
