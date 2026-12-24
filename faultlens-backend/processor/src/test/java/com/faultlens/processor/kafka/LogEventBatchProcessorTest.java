package com.faultlens.processor.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.processor.service.LogProcessorService;
import com.faultlens.processor.service.SourceProjectResolver;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

class LogEventBatchProcessorTest {
    @Test
    void failedProjectIsRetriedWithoutReprocessingSuccessfulProjectThenDlqed() {
        LogProcessorService processor = mock(LogProcessorService.class);
        SourceProjectResolver resolver = mock(SourceProjectResolver.class);
        KafkaTemplate<String, LogEventDto> dlq = successfulDlq();
        AtomicInteger projectOneCalls = new AtomicInteger();
        AtomicInteger projectTwoCalls = new AtomicInteger();
        doAnswer(invocation -> {
            long projectId = TenantContext.requireProjectId();
            if (projectId == 1L) {
                projectOneCalls.incrementAndGet();
                throw new IllegalStateException("database unavailable");
            }
            projectTwoCalls.incrementAndGet();
            return new LogProcessorService.BatchResult(List.of(), List.of());
        }).when(processor).processBatchAttempt(anyList(), any(LogProcessorService.AttemptCompletion.class));
        LogEventBatchProcessor batch = batchProcessor(processor, resolver, dlq, millis -> { });
        LogEventDto projectOne = event(1L);
        LogEventDto projectTwo = event(2L);

        batch.process(List.of(projectOne, projectTwo));

        assertThat(projectOneCalls.get()).isEqualTo(3);
        assertThat(projectTwoCalls.get()).isEqualTo(1);
        verify(dlq, times(1)).send("log-raw-dlq", projectOne);
        verify(dlq, never()).send("log-raw-dlq", projectTwo);
    }

    @Test
    void recoveredProjectIsNotSentToDlq() {
        LogProcessorService processor = mock(LogProcessorService.class);
        SourceProjectResolver resolver = mock(SourceProjectResolver.class);
        KafkaTemplate<String, LogEventDto> dlq = successfulDlq();
        AtomicInteger calls = new AtomicInteger();
        doAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("transient");
            }
            return new LogProcessorService.BatchResult(List.of(), List.of());
        }).when(processor).processBatchAttempt(anyList(), any(LogProcessorService.AttemptCompletion.class));

        batchProcessor(processor, resolver, dlq, millis -> { }).process(List.of(event(5L)));

        assertThat(calls.get()).isEqualTo(2);
        verify(dlq, never()).send(ArgumentMatchers.eq("log-raw-dlq"), ArgumentMatchers.any(LogEventDto.class));
    }

    @Test
    void failedDlqSendThrowsForRedelivery() {
        LogProcessorService processor = mock(LogProcessorService.class);
        SourceProjectResolver resolver = mock(SourceProjectResolver.class);
        KafkaTemplate<String, LogEventDto> dlq = mock(KafkaTemplate.class);
        doAnswer(invocation -> {
            throw new IllegalStateException("permanent failure");
        }).when(processor).processBatchAttempt(anyList(), any(LogProcessorService.AttemptCompletion.class));
        when(dlq.send("log-raw-dlq", event(7L)))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker unavailable")));

        assertThatThrownBy(() -> batchProcessor(processor, resolver, dlq, millis -> { })
                .process(List.of(event(7L)))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void interruptedRetryRestoresInterruptFlag() {
        LogProcessorService processor = mock(LogProcessorService.class);
        SourceProjectResolver resolver = mock(SourceProjectResolver.class);
        doAnswer(invocation -> {
            throw new IllegalStateException("failure");
        }).when(processor).processBatchAttempt(anyList(), any(LogProcessorService.AttemptCompletion.class));
        LogEventBatchProcessor batch = batchProcessor(processor, resolver, successfulDlq(), millis -> {
            throw new InterruptedException("stop");
        });

        assertThatThrownBy(() -> batch.process(List.of(event(8L))))
                .isInstanceOf(IllegalStateException.class);
        assertThat(Thread.interrupted()).isTrue();
    }

    @Test
    void unresolvedEventIsDlQedAndCounted() {
        LogProcessorService processor = mock(LogProcessorService.class);
        SourceProjectResolver resolver = mock(SourceProjectResolver.class);
        when(resolver.resolve(909L)).thenReturn(Optional.empty());
        KafkaTemplate<String, LogEventDto> dlq = successfulDlq();
        LogEventDto unresolved = LogEventDto.builder().labels(Map.of("sourceId", "909")).build();

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Metrics.addRegistry(registry);
        try {
            batchProcessor(processor, resolver, dlq, millis -> { }).process(List.of(unresolved));

            verify(dlq).send("log-raw-dlq", unresolved);
            verify(processor, never()).processBatchAttempt(anyList(), any(LogProcessorService.AttemptCompletion.class));
            assertThat(registry.counter("faultlens.logs.dlq").count()).isEqualTo(1.0);
        } finally {
            Metrics.removeRegistry(registry);
            registry.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void expiredBatchBudgetDlqsProjectPartsThatHaveNotBeenAttempted() {
        LogProcessorService processor = mock(LogProcessorService.class);
        SourceProjectResolver resolver = mock(SourceProjectResolver.class);
        KafkaTemplate<String, LogEventDto> dlq = mock(KafkaTemplate.class);
        AtomicLong nanoTime = new AtomicLong();
        doAnswer(invocation -> {
            nanoTime.set(11L);
            return new LogProcessorService.BatchResult(List.of(), List.of());
        }).when(processor).processBatchAttempt(anyList(), any(LogProcessorService.AttemptCompletion.class));
        LogEventDto completedProject = event(1L);
        LogEventDto pendingProject = event(2L);
        // Complete asynchronously so this also catches a zero-nanosecond DLQ timeout on expiry.
        when(dlq.send("log-raw-dlq", pendingProject)).thenReturn(CompletableFuture.supplyAsync(() -> {
            try {
                Thread.sleep(20L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return mock(SendResult.class);
        }));

        new LogEventBatchProcessor(processor, resolver, dlq, millis -> { }, nanoTime::get, 10L)
                .process(List.of(completedProject, pendingProject));

        verify(processor, times(1)).processBatchAttempt(anyList(), any(LogProcessorService.AttemptCompletion.class));
        verify(dlq).send("log-raw-dlq", pendingProject);
        verify(dlq, never()).send("log-raw-dlq", completedProject);
    }

    @Test
    void parseFailuresReturnedByAnAttemptAreSentToDlqOnce() {
        LogProcessorService processor = mock(LogProcessorService.class);
        SourceProjectResolver resolver = mock(SourceProjectResolver.class);
        KafkaTemplate<String, LogEventDto> dlq = successfulDlq();
        LogEventDto invalid = event(3L);
        doAnswer(invocation -> new LogProcessorService.BatchResult(List.of(), List.of(invalid)))
                .when(processor).processBatchAttempt(anyList(), any(LogProcessorService.AttemptCompletion.class));

        batchProcessor(processor, resolver, dlq, millis -> { }).process(List.of(invalid));

        verify(dlq, times(1)).send("log-raw-dlq", invalid);
    }

    @Test
    @SuppressWarnings("unchecked")
    void firstSynchronousDlqFailureStopsFurtherSendsAndThrows() {
        LogProcessorService processor = mock(LogProcessorService.class);
        SourceProjectResolver resolver = mock(SourceProjectResolver.class);
        KafkaTemplate<String, LogEventDto> dlq = mock(KafkaTemplate.class);
        LogEventDto first = distinctEvent("first");
        LogEventDto second = distinctEvent("second");
        LogEventDto third = distinctEvent("third");
        when(dlq.send("log-raw-dlq", first)).thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
        when(dlq.send("log-raw-dlq", second)).thenThrow(new IllegalStateException("metadata timeout"));
        doAnswer(invocation -> new LogProcessorService.BatchResult(List.of(), List.of(first, second, third)))
                .when(processor).processBatchAttempt(anyList(), any(LogProcessorService.AttemptCompletion.class));

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Metrics.addRegistry(registry);
        try {
            assertThatThrownBy(() -> batchProcessor(processor, resolver, dlq, millis -> { })
                    .process(List.of(first, second, third))).isInstanceOf(IllegalStateException.class);
            assertThat(registry.counter("faultlens.logs.dlq").count()).isZero();
        } finally {
            Metrics.removeRegistry(registry);
            registry.close();
        }

        verify(dlq, times(2)).send(ArgumentMatchers.eq("log-raw-dlq"), ArgumentMatchers.any(LogEventDto.class));
    }

    @Test
    void expiredDlqDeadlineThrowsWithoutLaunchingFurtherSends() {
        LogProcessorService processor = mock(LogProcessorService.class);
        SourceProjectResolver resolver = mock(SourceProjectResolver.class);
        KafkaTemplate<String, LogEventDto> dlq = successfulDlq();
        AtomicLong nanoTime = new AtomicLong();
        LogEventDto first = distinctEvent("first");
        LogEventDto second = distinctEvent("second");
        doAnswer(invocation -> new LogProcessorService.BatchResult(List.of(), List.of(first, second)))
                .when(processor).processBatchAttempt(anyList(), any(LogProcessorService.AttemptCompletion.class));
        when(dlq.send("log-raw-dlq", first)).thenAnswer(invocation -> {
            nanoTime.addAndGet(Duration.ofSeconds(11).toNanos());
            return CompletableFuture.completedFuture(mock(SendResult.class));
        });
        LogEventBatchProcessor batch = new LogEventBatchProcessor(processor, resolver, dlq, millis -> { },
                nanoTime::get, LogEventBatchProcessor.MAX_BATCH_DURATION.toNanos());

        assertThatThrownBy(() -> batch.process(List.of(first, second))).isInstanceOf(IllegalStateException.class);

        verify(dlq, never()).send("log-raw-dlq", second);
    }

    private static LogEventBatchProcessor batchProcessor(LogProcessorService processor,
            SourceProjectResolver resolver, KafkaTemplate<String, LogEventDto> dlq,
            LogEventBatchProcessor.Sleeper sleeper) {
        return new LogEventBatchProcessor(processor, resolver, dlq, sleeper, System::nanoTime,
                LogEventBatchProcessor.MAX_BATCH_DURATION.toNanos());
    }

    @SuppressWarnings("unchecked")
    private static KafkaTemplate<String, LogEventDto> successfulDlq() {
        KafkaTemplate<String, LogEventDto> dlq = mock(KafkaTemplate.class);
        when(dlq.send(ArgumentMatchers.eq("log-raw-dlq"), ArgumentMatchers.any(LogEventDto.class)))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
        return dlq;
    }

    /** Events compare by value, so tests that tell sends apart need different content. */
    private static LogEventDto distinctEvent(String message) {
        return LogEventDto.builder().workspaceId(1L).projectId(1L).message(message).build();
    }

    private static LogEventDto event(long projectId) {
        return LogEventDto.builder().workspaceId(1L).projectId(projectId).build();
    }
}
