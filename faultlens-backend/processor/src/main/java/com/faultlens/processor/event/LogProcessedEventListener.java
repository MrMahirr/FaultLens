package com.faultlens.processor.event;

import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.processor.kafka.LogErrorProducer;
import com.faultlens.processor.realtime.RealtimeLogPublisher;
import io.micrometer.core.instrument.Metrics;
import java.time.Duration;
import java.util.List;
import java.util.function.LongSupplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Slf4j
@Component
public class LogProcessedEventListener {
    static final String FAILURE_METRIC = "faultlens.processor.after_commit_failures";
    /** Bounds the launching of all error entries of one part: each blocked send costs up to max.block.ms (5 s). */
    static final Duration SEND_DEADLINE = Duration.ofSeconds(10);

    private final LogErrorProducer errorProducer;
    private final RealtimeLogPublisher realtimeLogPublisher;
    private final LongSupplier nanoClock;

    @Autowired
    public LogProcessedEventListener(LogErrorProducer errorProducer, RealtimeLogPublisher realtimeLogPublisher) {
        this(errorProducer, realtimeLogPublisher, System::nanoTime);
    }

    LogProcessedEventListener(LogErrorProducer errorProducer, RealtimeLogPublisher realtimeLogPublisher,
                              LongSupplier nanoClock) {
        this.errorProducer = errorProducer;
        this.realtimeLogPublisher = realtimeLogPublisher;
        this.nanoClock = nanoClock;
    }

    /**
     * Listens for log processing events and dispatches them to Kafka/WebSockets.
     * Executes AFTER the current database transaction commits.
     * If no transaction is active, it executes immediately (fallbackExecution = true).
     *
     * <p>Spring runs this in afterCompletion and swallows what it throws, so failures are handled
     * here: one failing entry must not stop the others, the realtime stage runs even when the error
     * queue fails, and the error queue stops launching sends once {@link #SEND_DEADLINE} has passed.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onLogProcessed(LogProcessedEvent event) {
        sendErrorEntries(event.toErrorQueue());
        publishRealtime(event.toPublish());
    }

    private void sendErrorEntries(List<LogEntryDto> entries) {
        long deadline = nanoClock.getAsLong() + SEND_DEADLINE.toNanos();
        for (int i = 0; i < entries.size(); i++) {
            if (nanoClock.getAsLong() - deadline >= 0) {
                int unsent = entries.size() - i;
                log.error("Project {}: send deadline passed, {} of {} error entries were not sent for analysis",
                        projectId(), unsent, entries.size());
                Metrics.counter(FAILURE_METRIC, "stage", "error-queue").increment(unsent);
                return;
            }
            try {
                errorProducer.send(entries.get(i));
            } catch (RuntimeException failure) {
                log.error("Project {}: could not send error entry {} for analysis",
                        projectId(), entries.get(i).getId(), failure);
                Metrics.counter(FAILURE_METRIC, "stage", "error-queue").increment();
            }
        }
    }

    private void publishRealtime(List<LogEntryDto> entries) {
        for (LogEntryDto entry : entries) {
            try {
                realtimeLogPublisher.publish(entry);
            } catch (RuntimeException failure) {
                log.error("Project {}: could not publish entry {} to realtime", projectId(), entry.getId(), failure);
                Metrics.counter(FAILURE_METRIC, "stage", "realtime").increment();
            }
        }
    }

    private static Long projectId() {
        var scope = TenantContext.current();
        return scope == null ? null : scope.projectId();
    }
}
