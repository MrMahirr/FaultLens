package com.faultlens.api.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class AlarmCooldownTest {
    private ValueOperations<String, String> values;
    private AlarmCooldown cooldown;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        values = mock(ValueOperations.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenReturn(values);
        cooldown = new AlarmCooldown(redis, 15);
    }

    @Test
    void realGroupIdsAreDeduplicatedPerProject() {
        ConcurrentHashMap<String, String> store = new ConcurrentHashMap<>();
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenAnswer(inv -> store.putIfAbsent(inv.getArgument(0), inv.getArgument(1)) == null);

        assertThat(cooldown.tryAcquire(1L, 42L)).isTrue();
        assertThat(cooldown.tryAcquire(1L, 42L)).isFalse();
        assertThat(cooldown.tryAcquire(2L, 42L)).isTrue();
        assertThat(store).containsOnlyKeys(
                "faultlens:alarm:group:project:1:group:42", "faultlens:alarm:group:project:2:group:42");
    }

    @Test
    void nullGroupIdIsNeverDeduplicated() {
        assertThat(cooldown.tryAcquire(1L, null)).isTrue();
        assertThat(cooldown.tryAcquire(1L, null)).isTrue();

        verify(values, never()).setIfAbsent(anyString(), anyString(), any(Duration.class));
    }
}
