package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.enums.Severity;
import com.faultlens.processor.event.LogProcessedEvent;
import com.faultlens.processor.kafka.LogEventBatchProcessor;
import com.faultlens.processor.model.LogEntry;
import com.faultlens.processor.repository.LogEntryRepository;
import io.micrometer.core.instrument.Metrics;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * A project part whose transaction committed but whose AFTER_COMMIT listener failed must not be
 * retried (that would store its rows twice) and must not reach the DLQ.
 */
@Import(AfterCommitFailureIT.FailingListenerConfig.class)
class AfterCommitFailureIT extends AbstractIntegrationTest {
    private static final String FAIL_MARKER = "after-commit-failure-";
    private static final AtomicInteger LISTENER_CALLS = new AtomicInteger();

    @Autowired
    private LogEventBatchProcessor batchProcessor;
    @Autowired
    private LogEntryRepository entries;
    @Autowired
    private Environment environment;

    @Test
    void committedPartWhoseAfterCommitListenerFailedIsStoredOnceAndNotDlqed() {
        ProjectSource source = createProjectSource();
        String marker = FAIL_MARKER + UUID.randomUUID();
        double failuresBefore = Metrics.counter("faultlens.processor.after_commit_failures", "stage", "synchronization").count();
        double dlqBefore = Metrics.counter("faultlens.logs.dlq").count();
        int callsBefore = LISTENER_CALLS.get();

        try (KafkaConsumer<String, String> dlq = dlqConsumer()) {
            dlq.subscribe(List.of("log-raw-dlq"));
            waitForAssignment(dlq);

            batchProcessor.process(List.of(fromSource(source, error(marker))));

            assertThat(noDlqMessageWith(dlq, marker)).isTrue();
        }

        List<LogEntry> stored = entries.findAll().stream()
                .filter(entry -> entry.getMessage().contains(marker)).toList();
        assertThat(stored).hasSize(1);
        assertThat(LISTENER_CALLS.get() - callsBefore).isEqualTo(1);
        assertThat(Metrics.counter("faultlens.processor.after_commit_failures", "stage", "synchronization").count() - failuresBefore)
                .isEqualTo(1.0);
        assertThat(Metrics.counter("faultlens.logs.dlq").count()).isEqualTo(dlqBefore);
    }

    private KafkaConsumer<String, String> dlqConsumer() {
        Map<String, Object> properties = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, environment.getRequiredProperty("spring.kafka.bootstrap-servers"),
                ConsumerConfig.GROUP_ID_CONFIG, "after-commit-it-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        return new KafkaConsumer<>(properties);
    }

    private static void waitForAssignment(KafkaConsumer<String, String> consumer) {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (consumer.assignment().isEmpty() && System.nanoTime() - deadline < 0) {
            consumer.poll(Duration.ofMillis(250));
        }
        assertThat(consumer.assignment()).isNotEmpty();
    }

    /** Polls for a few seconds; true if no DLQ message mentions the marker. */
    private static boolean noDlqMessageWith(KafkaConsumer<String, String> consumer, String marker) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() - deadline < 0) {
            for (var record : consumer.poll(Duration.ofMillis(250))) {
                if (record.value() != null && record.value().contains(marker)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static LogEventDto error(String marker) {
        return LogEventDto.builder().id(UUID.randomUUID().toString()).severity(Severity.ERROR)
                .serviceName("after-commit-it").message("java.lang.IllegalStateException: " + marker)
                .rawLine("java.lang.IllegalStateException: " + marker).timestamp(Instant.now()).build();
    }

    /** Test-only listener; it reacts to the marker alone so no other test is affected. */
    @TestConfiguration
    static class FailingListenerConfig {
        @Bean
        FailingAfterCommitListener failingAfterCommitListener() {
            return new FailingAfterCommitListener();
        }
    }

    /**
     * A {@code @TransactionalEventListener} cannot stand in here: Spring runs it in afterCompletion
     * and only logs its exceptions. A plain afterCommit synchronization is what propagates a failure
     * to the caller. This covers the safeguard in LogEventBatchProcessor for plain afterCommit
     * synchronizations; the production listener handles its own failures (LogProcessedEventListenerTest).
     */
    static class FailingAfterCommitListener {
        @EventListener
        void onProcessed(LogProcessedEvent event) {
            boolean marked = event.toPublish().stream().map(LogEntryDto::getMessage)
                    .anyMatch(message -> message != null && message.contains(FAIL_MARKER));
            if (marked && TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        LISTENER_CALLS.incrementAndGet();
                        throw new IllegalStateException("test-only AFTER_COMMIT failure");
                    }
                });
            }
        }
    }
}
