package com.faultlens.analyzer.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.analyzer.model.Analysis;
import com.faultlens.analyzer.repository.AnalysisRepository;
import com.faultlens.analyzer.service.AnalyzerService;
import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.tenant.TenantKafkaHeaders;
import com.faultlens.common.tenant.TenantScope;
import com.faultlens.processor.service.RecordTenantScopeResolver;
import com.faultlens.processor.service.SourceProjectResolver;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class LogErrorConsumerTest {
    private AnalyzerService analyzer;
    private AnalysisRepository repository;
    private ValueOperations<String, String> values;
    private LogErrorConsumer consumer;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        analyzer = mock(AnalyzerService.class);
        repository = mock(AnalysisRepository.class);
        values = mock(ValueOperations.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenReturn(values);
        when(repository.findFirstByProjectIdAndLogGroupIdOrderByAnalyzedAtDesc(any(), any())).thenReturn(Optional.empty());
        consumer = new LogErrorConsumer(analyzer, repository, new AnalysisThrottle(redis),
                new RecordTenantScopeResolver(mock(SourceProjectResolver.class)));
    }

    @Test
    void concurrentErrorsOfOneGroupAreAnalysedOnce() throws Exception {
        // Behaves like Redis SET NX: only the first claim per key succeeds.
        ConcurrentHashMap<String, String> store = new ConcurrentHashMap<>();
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenAnswer(inv -> store.putIfAbsent(inv.getArgument(0), inv.getArgument(1)) == null);

        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        for (int i = 0; i < 100; i++) {
            pool.submit(() -> {
                start.await();
                consumer.consume(record(entry(42L)));
                return null;
            });
        }
        start.countDown();
        pool.shutdown();
        assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();

        verify(analyzer, times(1)).analyze(any());
        verify(values, times(100)).setIfAbsent(eq("faultlens:analysis:group:project:1:group:42"), eq("1"), eq(Duration.ofHours(1)));
    }

    @Test
    void groupAnalysedWithinTheLastHourIsSkippedWithoutTouchingRedis() {
        Analysis recent = new Analysis();
        recent.setAnalyzedAt(Instant.now().minusSeconds(600));
        when(repository.findFirstByProjectIdAndLogGroupIdOrderByAnalyzedAtDesc(1L, 7L)).thenReturn(Optional.of(recent));

        consumer.consume(record(entry(7L)));

        verify(analyzer, never()).analyze(any());
        verify(values, never()).setIfAbsent(anyString(), anyString(), any(Duration.class));
    }

    @Test
    void redisOutageFallsBackToTheDatabaseCheck() {
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new RedisConnectionFailureException("down"));

        consumer.consume(record(entry(9L)));

        verify(analyzer).analyze(any());
    }

    @Test
    void entryWithoutGroupIsAnalysed() {
        consumer.consume(record(entry(null)));

        verify(analyzer).analyze(any());
        verify(values, never()).setIfAbsent(anyString(), anyString(), any(Duration.class));
    }

    @Test
    void unresolvedRecordAndTombstoneAreSkipped() {
        consumer.consume(new ConsumerRecord<>("log-errors", 0, 0L, null, entry(1L)));
        consumer.consume(new ConsumerRecord<>("log-errors", 0, 1L, null, null));

        verify(analyzer, never()).analyze(any());
    }

    @Test
    void legacyRecordResolvesItsProjectFromTheSource() {
        SourceProjectResolver sourceResolver = mock(SourceProjectResolver.class);
        when(sourceResolver.resolve(19L)).thenReturn(Optional.of(new TenantScope(4L, 5L, false)));
        LogErrorConsumer legacyConsumer = new LogErrorConsumer(analyzer, repository, new AnalysisThrottle(mockRedis()),
                new RecordTenantScopeResolver(sourceResolver));
        LogEntryDto entry = LogEntryDto.builder().sourceId(19L).message("legacy").build();
        ConsumerRecord<String, LogEntryDto> record = new ConsumerRecord<>("log-errors", 0, 0L, null, entry);

        legacyConsumer.consume(record);

        verify(analyzer).analyze(entry);
        verify(sourceResolver).resolve(19L);
    }

    private static LogEntryDto entry(Long groupId) {
        return LogEntryDto.builder().groupId(groupId).message("boom").build();
    }

    private static ConsumerRecord<String, LogEntryDto> record(LogEntryDto entry) {
        RecordHeaders headers = new RecordHeaders();
        TenantKafkaHeaders.write(headers, 1L, 1L);
        ConsumerRecord<String, LogEntryDto> record = new ConsumerRecord<>("log-errors", 0, 0L, null, entry);
        headers.forEach(header -> record.headers().add(header));
        return record;
    }

    @SuppressWarnings("unchecked")
    private StringRedisTemplate mockRedis() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> operations = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(operations);
        when(operations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        return redis;
    }
}
