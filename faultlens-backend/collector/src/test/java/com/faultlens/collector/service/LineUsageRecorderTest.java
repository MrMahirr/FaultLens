package com.faultlens.collector.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.common.tenant.DailyLineQuota;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LineUsageRecorderTest {
    private final DailyLineQuota quota = mock(DailyLineQuota.class);
    private final LineUsageRecorder usage = new LineUsageRecorder(quota);

    @Test
    void addsTheCountsPerWorkspaceOnceAndThenNothing() {
        usage.count(1L);
        usage.count(1L);
        usage.count(2L);
        usage.count(null);

        usage.flush();
        usage.flush();

        verify(quota).add(1L, 2);
        verify(quota).add(2L, 1);
        verify(quota, times(2)).add(anyLong(), anyLong());
    }

    @Test
    void countsOfAFailedAddAreKeptAndAddedOnceNotTwice() {
        usage.count(1L);
        usage.count(1L);
        doThrow(new IllegalStateException("redis down")).when(quota).add(1L, 2);
        usage.flush();

        usage.count(1L); // arrives while the add is failing
        doNothing().when(quota).add(1L, 3);
        usage.flush();
        usage.flush();

        verify(quota).add(1L, 3);
        verify(quota, times(2)).add(anyLong(), anyLong());
    }

    @Test
    void anUnreadableQuotaMeansNothingIsExhausted() {
        when(quota.exhausted(Set.of(1L))).thenThrow(new IllegalStateException("redis down"));

        assertThat(usage.exhaustedAmong(Set.of(1L))).isEmpty();
        assertThat(usage.exhaustedAmong(Set.of())).isEmpty();
        verify(quota, never()).exhausted(Set.of());
    }
}
