package com.faultlens.api.alarm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.model.AlarmRule;
import com.faultlens.api.model.AlarmRuleType;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AlarmRuleCacheTest {
    private AlarmRuleLoader loader;
    private AtomicLong nanoTime;
    private AlarmRuleCache cache;

    @BeforeEach
    void setUp() {
        loader = mock(AlarmRuleLoader.class);
        nanoTime = new AtomicLong(100L);
        cache = new AlarmRuleCache(loader, nanoTime::get);
    }

    @Test
    void rulesAreCachedPerProjectUntilTheMonotonicTtlExpires() {
        when(loader.loadForProject(10L)).thenReturn(List.of(rule(1L)));
        when(loader.loadForProject(20L)).thenReturn(List.of(rule(2L)));

        assertThat(cache.rulesFor(10L)).extracting(rule -> rule.rule().getId()).containsExactly(1L);
        assertThat(cache.rulesFor(10L)).extracting(rule -> rule.rule().getId()).containsExactly(1L);
        assertThat(cache.rulesFor(20L)).extracting(rule -> rule.rule().getId()).containsExactly(2L);
        verify(loader, times(1)).loadForProject(10L);
        verify(loader, times(1)).loadForProject(20L);

        nanoTime.addAndGet(AlarmRuleCache.TTL_NANOS);
        when(loader.loadForProject(10L)).thenReturn(List.of(rule(3L)));
        assertThat(cache.rulesFor(10L)).extracting(rule -> rule.rule().getId()).containsExactly(3L);
    }

    @Test
    void failedReloadKeepsRulesAndOnlyTheFailedLoadUsesBackoff() {
        when(loader.loadForProject(1L)).thenReturn(List.of(rule(1L)))
                .thenThrow(new IllegalStateException("database unavailable"))
                .thenReturn(List.of(rule(2L)));
        assertThat(cache.rulesFor(1L)).extracting(rule -> rule.rule().getId()).containsExactly(1L);
        nanoTime.addAndGet(AlarmRuleCache.TTL_NANOS);

        assertThat(cache.rulesFor(1L)).extracting(rule -> rule.rule().getId()).containsExactly(1L);
        assertThat(cache.rulesFor(1L)).extracting(rule -> rule.rule().getId()).containsExactly(1L);
        verify(loader, times(2)).loadForProject(1L);

        cache.markStale(1L);
        assertThat(cache.rulesFor(1L)).extracting(rule -> rule.rule().getId()).containsExactly(2L);
        verify(loader, times(3)).loadForProject(1L);
    }

    @Test
    void failedReloadStaysStaleAndRetriesAfterBackoffUntilItSucceeds() {
        when(loader.loadForProject(1L)).thenReturn(List.of(rule(1L)))
                .thenThrow(new IllegalStateException("database unavailable"))
                .thenReturn(List.of(rule(2L)));
        assertThat(cache.rulesFor(1L)).extracting(rule -> rule.rule().getId()).containsExactly(1L);

        cache.markStale(1L);
        assertThat(cache.rulesFor(1L)).extracting(rule -> rule.rule().getId()).containsExactly(1L);
        assertThat(cache.rulesFor(1L)).extracting(rule -> rule.rule().getId()).containsExactly(1L);
        verify(loader, times(2)).loadForProject(1L);

        // Even without another markStale, the entry stays stale and retries once the backoff elapses.
        nanoTime.addAndGet(AlarmRuleCache.FAILED_RELOAD_BACKOFF_NANOS);
        assertThat(cache.rulesFor(1L)).extracting(rule -> rule.rule().getId()).containsExactly(2L);
        assertThat(cache.rulesFor(1L)).extracting(rule -> rule.rule().getId()).containsExactly(2L);
        verify(loader, times(3)).loadForProject(1L);
    }

    @Test
    void emptyRulesAreCachedAndInvalidationAffectsOnlyThatProject() {
        when(loader.loadForProject(1L)).thenReturn(List.of());
        when(loader.loadForProject(2L)).thenReturn(List.of(rule(2L)));
        assertThat(cache.rulesFor(1L)).isEmpty();
        assertThat(cache.rulesFor(1L)).isEmpty();
        assertThat(cache.rulesFor(2L)).hasSize(1);

        cache.markStale(1L);
        assertThat(cache.rulesFor(1L)).isEmpty();
        assertThat(cache.rulesFor(2L)).hasSize(1);
        verify(loader, times(2)).loadForProject(1L);
        verify(loader, times(1)).loadForProject(2L);
    }

    @Test
    void invalidationDuringLoadRemainsStaleForTheNextEvent() throws Exception {
        CountDownLatch loading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(loader.loadForProject(7L)).thenAnswer(invocation -> {
            loading.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return List.of(rule(1L));
        }).thenReturn(List.of(rule(2L)));

        Thread firstLoad = new Thread(() -> cache.rulesFor(7L));
        firstLoad.start();
        assertThat(loading.await(5, TimeUnit.SECONDS)).isTrue();
        cache.markStale(7L);
        release.countDown();
        firstLoad.join(5_000L);
        assertThat(firstLoad.isAlive()).isFalse();

        assertThat(cache.rulesFor(7L)).extracting(rule -> rule.rule().getId()).containsExactly(2L);
        verify(loader, times(2)).loadForProject(7L);
    }

    @Test
    void cacheRemainsBounded() {
        when(loader.loadForProject(anyLong())).thenReturn(List.of());
        for (long projectId = 1; projectId <= AlarmRuleCache.MAX_PROJECTS + 1L; projectId++) {
            cache.rulesFor(projectId);
        }

        assertThat(cache.cachedProjects()).isEqualTo(AlarmRuleCache.MAX_PROJECTS);
    }

    private static AlarmRule rule(Long id) {
        return AlarmRule.builder().id(id).name("rule " + id).type(AlarmRuleType.NEW_GROUP).build();
    }
}
