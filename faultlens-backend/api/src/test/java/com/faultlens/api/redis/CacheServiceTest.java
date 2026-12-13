package com.faultlens.api.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.faultlens.common.tenant.TenantContext;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.ObjectMapper;

class CacheServiceTest {
    private final Map<String, String> stored = new HashMap<>();
    private CacheService cache;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(values.get(anyString())).thenAnswer(inv -> stored.get(inv.<String>getArgument(0)));
        doAnswer(inv -> stored.put(inv.getArgument(0), inv.getArgument(1)))
                .when(values).set(anyString(), anyString(), any(Duration.class));
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenReturn(values);
        cache = new CacheService(redis, new ObjectMapper());
    }

    @Test
    void projectsDoNotShareWindowStats() {
        assertSeparate(total -> cache.getStats(60, () -> Map.of("total", total)));
        assertThat(stored).containsOnlyKeys("faultlens:stats:7:60", "faultlens:stats:8:60");
    }

    @Test
    void projectsDoNotShareSourceStats() {
        assertSeparate(total -> cache.getStats(null, "24h", () -> Map.of("total", total)));
        assertThat(stored).containsOnlyKeys("faultlens:stats:7:all:24h", "faultlens:stats:8:all:24h");
    }

    @Test
    void withoutAProjectNothingIsComputedOrCached() {
        assertThatThrownBy(() -> cache.getStats(60, () -> Map.of("total", 1L)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(stored).isEmpty();
    }

    private static void assertSeparate(Function<Long, Map<String, Long>> stats) {
        assertThat(TenantContext.runAs(1L, 7L, () -> stats.apply(70L))).containsEntry("total", 70L);
        assertThat(TenantContext.runAs(1L, 8L, () -> stats.apply(80L))).containsEntry("total", 80L);
        // The later value is not computed: each project reads back its own entry.
        assertThat(TenantContext.runAs(1L, 7L, () -> stats.apply(99L))).containsEntry("total", 70L);
        assertThat(TenantContext.runAs(1L, 8L, () -> stats.apply(99L))).containsEntry("total", 80L);
    }
}
