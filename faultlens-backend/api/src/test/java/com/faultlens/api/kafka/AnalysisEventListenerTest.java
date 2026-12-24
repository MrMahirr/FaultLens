package com.faultlens.api.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.service.AlarmDispatcherService;
import com.faultlens.common.dto.AnalysisResultDto;
import com.faultlens.common.tenant.TenantKafkaHeaders;
import com.faultlens.processor.service.RecordTenantScopeResolver;
import com.faultlens.processor.service.SourceProjectResolver;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class AnalysisEventListenerTest {
    private AlarmDispatcherService dispatcher;
    private ValueOperations<String, String> values;
    private AnalysisEventListener listener;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        dispatcher = mock(AlarmDispatcherService.class);
        values = mock(ValueOperations.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenReturn(values);
        listener = new AnalysisEventListener(dispatcher, new AlarmCooldown(redis, 15),
                new RecordTenantScopeResolver(mock(SourceProjectResolver.class)));
    }

    @Test
    void hundredAnalysesOfOneGroupRaiseOneAlarmPerCooldown() {
        ConcurrentHashMap<String, String> store = new ConcurrentHashMap<>();
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenAnswer(inv -> store.putIfAbsent(inv.getArgument(0), inv.getArgument(1)) == null);

        for (int i = 0; i < 100; i++) {
            listener.consume(record(analysis(42L)));
        }
        listener.consume(record(analysis(43L)));

        verify(dispatcher, times(2)).dispatchAlarm(any());
        verify(values, times(100)).setIfAbsent(eq("faultlens:alarm:group:project:1:group:42"), eq("1"), eq(Duration.ofMinutes(15)));
        assertThat(store).containsOnlyKeys("faultlens:alarm:group:project:1:group:42", "faultlens:alarm:group:project:1:group:43");
    }

    @Test
    void redisOutageStillRaisesTheAlarm() {
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new RedisConnectionFailureException("down"));

        listener.consume(record(analysis(42L)));

        verify(dispatcher).dispatchAlarm(any());
    }

    @Test
    void analysesWithoutAGroupAreNeverDeduplicated() {
        listener.consume(record(analysis(null), 1L));
        listener.consume(record(analysis(null), 1L));
        listener.consume(record(analysis(null), 2L));

        verify(values, never()).setIfAbsent(anyString(), anyString(), any(Duration.class));
        verify(dispatcher, times(3)).dispatchAlarm(any());
    }

    private static AnalysisResultDto analysis(Long groupId) {
        return AnalysisResultDto.builder().id(1L).logGroupId(groupId).confidenceScore(0.9).build();
    }

    private static ConsumerRecord<String, AnalysisResultDto> record(AnalysisResultDto analysis) {
        return record(analysis, 1L);
    }

    private static ConsumerRecord<String, AnalysisResultDto> record(AnalysisResultDto analysis, long projectId) {
        RecordHeaders headers = new RecordHeaders();
        TenantKafkaHeaders.write(headers, 1L, projectId);
        ConsumerRecord<String, AnalysisResultDto> record = new ConsumerRecord<>("log-analysis", 0, 0L, null, analysis);
        headers.forEach(header -> record.headers().add(header));
        return record;
    }
}
