package com.faultlens.processor.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.processor.kafka.LogErrorProducer;
import com.faultlens.processor.realtime.RealtimeLogPublisher;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LogProcessedEventListenerTest {
    private LogErrorProducer producer;
    private RealtimeLogPublisher realtime;
    private SimpleMeterRegistry registry;
    private AtomicLong clock;
    private LogProcessedEventListener listener;

    @BeforeEach
    void setUp() {
        producer = mock(LogErrorProducer.class);
        realtime = mock(RealtimeLogPublisher.class);
        registry = new SimpleMeterRegistry();
        Metrics.addRegistry(registry);
        clock = new AtomicLong();
        listener = new LogProcessedEventListener(producer, realtime, clock::get);
    }

    @AfterEach
    void tearDown() {
        Metrics.removeRegistry(registry);
        registry.close();
    }

    @Test
    void failingFirstEntryDoesNotStopTheOthersOrRealtime() {
        List<LogEntryDto> entries = entries(3);
        doThrow(new IllegalStateException("metadata")).when(producer).send(entries.get(0));

        listener.onLogProcessed(new LogProcessedEvent(entries, entries));

        verify(producer).send(entries.get(1));
        verify(producer).send(entries.get(2));
        verify(realtime, times(3)).publish(any(LogEntryDto.class));
        assertThat(failures("error-queue")).isEqualTo(1.0);
    }

    @Test
    void failingRealtimeDoesNotStopErrorEntries() {
        List<LogEntryDto> entries = entries(2);
        doThrow(new IllegalStateException("redis")).when(realtime).publish(entries.get(0));

        listener.onLogProcessed(new LogProcessedEvent(entries, entries));

        verify(producer, times(2)).send(any(LogEntryDto.class));
        verify(realtime).publish(entries.get(1));
        assertThat(failures("realtime")).isEqualTo(1.0);
    }

    @Test
    void deadlineStopsFurtherSendsAndCountsTheUnsentOnes() {
        List<LogEntryDto> entries = entries(4);
        // The failed send blocks past the deadline, as a metadata wait would.
        doAnswer(invocation -> {
            clock.addAndGet(Duration.ofSeconds(11).toNanos());
            throw new IllegalStateException("blocked");
        }).when(producer).send(entries.get(0));

        listener.onLogProcessed(new LogProcessedEvent(entries, entries));

        verify(producer, times(1)).send(any(LogEntryDto.class));
        verify(realtime, times(4)).publish(any(LogEntryDto.class));
        assertThat(failures("error-queue")).isEqualTo(4.0);
    }

    private double failures(String stage) {
        return registry.counter("faultlens.processor.after_commit_failures", "stage", stage).count();
    }

    private static List<LogEntryDto> entries(int count) {
        return IntStream.range(0, count)
                .mapToObj(i -> LogEntryDto.builder().id((long) i).message("m" + i).build()).toList();
    }
}
