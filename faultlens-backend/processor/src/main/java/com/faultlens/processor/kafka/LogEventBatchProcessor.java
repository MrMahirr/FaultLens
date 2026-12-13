package com.faultlens.processor.kafka;

import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import com.faultlens.processor.service.LogProcessorService;
import com.faultlens.processor.service.SourceProjectResolver;
import io.micrometer.core.instrument.Metrics;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Iterator;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/** Coordinates tenant-isolated processing attempts and sends only terminal failures to the DLQ. */
@Slf4j
@Component
public class LogEventBatchProcessor {
    private static final Duration DLQ_TIMEOUT = Duration.ofSeconds(10);
    static final Duration MAX_BATCH_DURATION = Duration.ofSeconds(120);
    private static final long RETRY_DELAY_MILLIS = 1_000L;

    private final LogProcessorService processor;
    private final SourceProjectResolver resolver;
    private final KafkaTemplate<String, LogEventDto> dlq;
    private final Sleeper sleeper;
    private final LongSupplier nanoClock;
    private final long maxBatchNanos;

    @Autowired
    public LogEventBatchProcessor(LogProcessorService processor, SourceProjectResolver resolver,
            @Qualifier("processorLogEventKafkaTemplate") KafkaTemplate<String, LogEventDto> dlq) {
        this(processor, resolver, dlq, Thread::sleep, System::nanoTime, MAX_BATCH_DURATION.toNanos());
    }

    LogEventBatchProcessor(LogProcessorService processor, SourceProjectResolver resolver,
            KafkaTemplate<String, LogEventDto> dlq, Sleeper sleeper, LongSupplier nanoClock, long maxBatchNanos) {
        this.processor = processor;
        this.resolver = resolver;
        this.dlq = dlq;
        this.sleeper = sleeper;
        this.nanoClock = nanoClock;
        this.maxBatchNanos = maxBatchNanos;
    }

    /**
     * Processes each project in independent transactions, retrying failed project parts in waves.
     * The attempt budget is 120 s, but it is only checked between attempts: the worst case is the
     * budget plus the project attempt running when it expires (bounded only by the database and
     * transaction timeouts, not by this class) plus about 15 s for the DLQ (see
     * {@code sendDlqTogether}). Remaining parts go to the DLQ when the budget expires. A DLQ failure
     * or interruption can redeliver already committed parts; those are the only expected
     * duplicates introduced here.
     */
    public void process(List<LogEventDto> events) {
        long startedAt = nanoClock.getAsLong();
        Map<TenantScope, List<LogEventDto>> parts = new LinkedHashMap<>();
        List<LogEventDto> terminal = new ArrayList<>();
        for (LogEventDto event : events) {
            Optional<TenantScope> resolved = scopeOf(event);
            if (resolved.isEmpty()) {
                terminal.add(event);
                continue;
            }
            TenantScope scope = resolved.get();
            event.setWorkspaceId(scope.workspaceId());
            event.setProjectId(scope.projectId());
            parts.computeIfAbsent(scope, ignored -> new ArrayList<>()).add(event);
        }

        Map<TenantScope, List<LogEventDto>> failed = new LinkedHashMap<>(parts);
        Map<TenantScope, List<LogEventDto>> malformed = new LinkedHashMap<>();
        for (int attempt = 0; attempt < 3 && !failed.isEmpty(); attempt++) {
            if (attempt > 0) {
                if (!pauseBeforeRetry(startedAt)) {
                    break;
                }
            }
            Map<TenantScope, List<LogEventDto>> next = new LinkedHashMap<>();
            Iterator<Map.Entry<TenantScope, List<LogEventDto>>> iterator = failed.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<TenantScope, List<LogEventDto>> part = iterator.next();
                if (expired(startedAt)) {
                    next.put(part.getKey(), part.getValue());
                    while (iterator.hasNext()) {
                        Map.Entry<TenantScope, List<LogEventDto>> remaining = iterator.next();
                        next.put(remaining.getKey(), remaining.getValue());
                    }
                    break;
                }
                LogProcessorService.AttemptCompletion completion = new LogProcessorService.AttemptCompletion();
                try {
                    LogProcessorService.BatchResult result = TenantContext.runAs(part.getKey().workspaceId(),
                            part.getKey().projectId(), () -> processor.processBatchAttempt(part.getValue(), completion));
                    malformed.put(part.getKey(), result.invalidEvents());
                } catch (RuntimeException failure) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw failure;
                    }
                    if (completion.committed()) {
                        // Safeguard for plain afterCommit synchronizations only: @TransactionalEventListener
                        // runs in afterCompletion and never throws here (LogProcessedEventListener handles
                        // its own failures). Without it a throwing synchronization would re-store the rows.
                        log.error("Project {} raw log batch committed but an AFTER_COMMIT listener failed",
                                part.getKey().projectId(), failure);
                        Metrics.counter("faultlens.processor.after_commit_failures", "stage", "synchronization")
                                .increment();
                        if (completion.result() != null) {
                            malformed.put(part.getKey(), completion.result().invalidEvents());
                        }
                        continue;
                    }
                    log.warn("Project {} raw log batch attempt {} failed", part.getKey().projectId(), attempt + 1, failure);
                    next.put(part.getKey(), part.getValue());
                }
            }
            failed = next;
            if (expired(startedAt)) {
                break;
            }
        }
        failed.values().forEach(terminal::addAll);
        malformed.values().forEach(terminal::addAll);
        sendDlqTogether(terminal);
    }

    private Optional<TenantScope> scopeOf(LogEventDto event) {
        if (event == null) {
            return Optional.empty();
        }
        if (event.getWorkspaceId() != null && event.getProjectId() != null) {
            return Optional.of(new TenantScope(event.getWorkspaceId(), event.getProjectId(), false));
        }
        Long sourceId = sourceId(event);
        return sourceId == null ? Optional.empty() : resolver.resolve(sourceId);
    }

    private Long sourceId(LogEventDto event) {
        if (event.getLabels() == null) {
            return null;
        }
        try {
            return Long.valueOf(event.getLabels().get("sourceId"));
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private boolean pauseBeforeRetry(long startedAt) {
        long remaining = maxBatchNanos - elapsed(startedAt);
        if (remaining <= TimeUnit.MILLISECONDS.toNanos(RETRY_DELAY_MILLIS)) {
            return false;
        }
        try {
            sleeper.sleep(RETRY_DELAY_MILLIS);
            return !expired(startedAt);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted between project processing attempts", interrupted);
        }
    }

    private boolean expired(long startedAt) {
        return elapsed(startedAt) >= maxBatchNanos;
    }

    private long elapsed(long startedAt) {
        return nanoClock.getAsLong() - startedAt;
    }

    /**
     * Sends the events to the DLQ under one monotonic deadline ({@link #DLQ_TIMEOUT} from the call)
     * that covers launching and waiting. {@code KafkaProducer.send} blocks the caller on missing
     * topic metadata for up to {@code max.block.ms} (5 s on the DLQ producer), so launching stops at
     * the first synchronous failure or once the deadline has passed, and the batch is redelivered.
     * Worst case: the deadline plus one blocked send, about 15 s, far below max.poll.interval.ms.
     * Sends that were already started are still awaited (within the deadline) before throwing, so
     * none is left unreported.
     */
    private void sendDlqTogether(List<LogEventDto> events) {
        if (events.isEmpty()) {
            return;
        }
        long deadline = nanoClock.getAsLong() + DLQ_TIMEOUT.toNanos();
        List<CompletableFuture<?>> sends = new ArrayList<>(events.size());
        RuntimeException failure = null;
        for (LogEventDto event : events) {
            if (nanoClock.getAsLong() - deadline >= 0) {
                failure = new IllegalStateException("DLQ deadline passed after launching "
                        + sends.size() + " of " + events.size() + " sends");
                break;
            }
            try {
                sends.add(dlq.send("log-raw-dlq", event));
            } catch (RuntimeException launchFailure) {
                failure = launchFailure;
                break;
            }
        }
        try {
            long remaining = Math.max(0L, deadline - nanoClock.getAsLong());
            CompletableFuture.allOf(sends.toArray(CompletableFuture[]::new))
                    .get(remaining, TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while sending raw events to DLQ", interrupted);
        } catch (Exception waitFailure) {
            if (failure != null) {
                waitFailure.addSuppressed(failure);
            }
            throw new IllegalStateException("Could not send raw events to DLQ", waitFailure);
        }
        if (failure != null) {
            throw new IllegalStateException("Could not send raw events to DLQ", failure);
        }
        Metrics.counter("faultlens.logs.dlq").increment(events.size());
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }
}
