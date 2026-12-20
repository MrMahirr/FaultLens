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

import com.faultlens.common.tenant.DailyLineQuota;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LineUsageRecorderTest {
    private final DailyLineQuota quota = mock(DailyLineQuota.class);
    private static final LocalDate DAY = LocalDate.of(2026, 3, 10);
    private final Clock clock = Clock.fixed(Instant.parse("2026-03-10T12:00:00Z"), ZoneOffset.UTC);
    private final LineUsageRecorder usage = new LineUsageRecorder(quota, clock);

    @Test
    void addsTheCountsPerWorkspaceOnceAndThenNothing() {
        usage.count(1L);
        usage.count(1L);
        usage.count(2L);
        usage.count(null);

        usage.flush();
        usage.flush();

        verify(quota).add(1L, DAY, 2);
        verify(quota).add(2L, DAY, 1);
        verify(quota, times(2)).add(anyLong(), any(), anyLong());
    }

    @Test
    void countsOfAFailedAddAreKeptAndAddedOnceNotTwice() {
        usage.count(1L);
        usage.count(1L);
        doThrow(new IllegalStateException("redis down")).when(quota).add(1L, DAY, 2);
        usage.flush();

        usage.count(1L); // arrives while the add is failing
        doNothing().when(quota).add(1L, DAY, 3);
        usage.flush();
        usage.flush();

        verify(quota).add(1L, DAY, 3);
        verify(quota, times(2)).add(anyLong(), any(), anyLong());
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
        usage.count(1L);
        usage.count(2L);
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
        recorder.count(1L);
        doThrow(new IllegalStateException("down")).when(quota).add(anyLong(), any(), anyLong());
        recorder.flush();
        now[0] = Instant.parse("2026-03-11T00:00:30Z").toEpochMilli();
        recorder.count(1L);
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
        recorder.count(1L);
        now[0] = Instant.parse("2026-03-14T00:00:01Z").toEpochMilli();

        recorder.flush();

        verify(quota, never()).add(anyLong(), any(), anyLong());
    }
}
