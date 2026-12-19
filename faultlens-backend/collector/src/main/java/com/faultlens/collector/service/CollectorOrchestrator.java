package com.faultlens.collector.service;

import com.faultlens.collector.adapter.ConnectionTestResult;
import com.faultlens.collector.adapter.LogSourceAdapter;
import com.faultlens.collector.adapter.ReadPosition;
import com.faultlens.collector.adapter.ResumableLogSourceAdapter;
import com.faultlens.collector.adapter.SourceSink;
import com.faultlens.collector.adapter.SshAdapter;
import com.faultlens.collector.kafka.LogEventProducer;
import com.faultlens.collector.model.LogSource;
import com.faultlens.collector.repository.LogSourceRepository;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.tenant.TenantContext;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Runs the source adapters of this instance.
 *
 * <p>P08 — several instances: a source is collected only by the instance holding its
 * {@link SourceLeaseManager lease}. {@link #reconcile()} claims enabled sources nobody collects
 * (also those of a crashed instance, once its lease expired) and stops local ones that were
 * disabled or deleted elsewhere; {@link #heartbeat()} renews our leases and stops any source
 * whose lease another instance took over (it was edited there).
 */
@Slf4j
@Service
public class CollectorOrchestrator {
    private final LogSourceRepository repository;
    private final LogEventProducer producer;
    private final SourceLeaseManager leases;
    private final SourceHealthReporter health;
    private final Map<com.faultlens.common.enums.LogSourceType, LogSourceAdapter> adapters;
    private final Map<Long, RunningTask> runningTasks = new ConcurrentHashMap<>();
    /** Sources stopped on purpose; their task ending is not an error. */
    private final Set<Long> stopping = ConcurrentHashMap.newKeySet();
    /** Sources halted on a non-retryable adapter error (e.g. HOST_KEY_MISMATCH, SSH_AUTH_FAILED). */
    private final Set<Long> haltedSources = ConcurrentHashMap.newKeySet();
    /** Latest delivery time per source not yet written; one UPDATE per source per flush. */
    private final Map<Long, LastSeen> pendingLastSeen = new ConcurrentHashMap<>();
    private final Map<Long, MultilineAggregator> aggregators = new ConcurrentHashMap<>();
    private final ExecutorService executorService = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable);
        thread.setName("faultlens-collector-" + thread.threadId());
        thread.setDaemon(true);
        return thread;
    });

    public CollectorOrchestrator(LogSourceRepository repository, LogEventProducer producer, List<LogSourceAdapter> adapters,
                                 SourceLeaseManager leases, SourceHealthReporter health) {
        this.repository = repository;
        this.producer = producer;
        this.leases = leases;
        this.health = health;
        this.adapters = new EnumMap<>(com.faultlens.common.enums.LogSourceType.class);
        adapters.forEach(adapter -> this.adapters.put(adapter.getType(), adapter));
    }

    /**
     * Records logs pushed to an HTTP source (P10 / 1.2): marks it connected and updates its
     * last-seen time (written by {@link #flushLastSeen()}, like collected sources).
     */
    public void recordPushed(LogSource source) {
        health.connected(source);
        seen(source, Instant.now());
    }

    /**
     * A started source with the adapter that runs it. Kept in memory, so stopping needs no lookup of
     * the source: it may be deleted by now, or edited to another type (and so another adapter).
     */
    private record RunningTask(LogSource source, LogSourceAdapter adapter, Future<?> future, ReadPosition position) {
    }

    /** Latest delivery of a source, with the project its row is updated in. */
    private record LastSeen(Instant at, Long workspaceId, Long projectId) {
        static LastSeen latest(LastSeen a, LastSeen b) {
            return a.at().isAfter(b.at()) ? a : b;
        }
    }

    private void seen(LogSource source, Instant at) {
        pendingLastSeen.merge(source.getId(), new LastSeen(at, source.getWorkspaceId(), source.getProjectId()),
                LastSeen::latest);
    }

    private static boolean isPushed(LogSource source) {
        return source.getType() != null && source.getType().isPushed();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        reconcile();
    }

    /**
     * Claims enabled sources that nobody collects, and stops local sources that are no longer
     * enabled (changed by another instance).
     */
    @Scheduled(initialDelayString = "${faultlens.collector.lease.reconcile-ms:15000}",
            fixedDelayString = "${faultlens.collector.lease.reconcile-ms:15000}")
    public void reconcile() {
        List<LogSource> enabled;
        try {
            enabled = TenantContext.runAsSystem("the collector runs the sources of all projects",
                    repository::findByEnabledTrue);
        } catch (RuntimeException ex) {
            log.warn("Collector reconcile skipped: could not load sources", ex);
            return;
        }
        Set<Long> enabledIds = enabled.stream().map(LogSource::getId).collect(Collectors.toSet());
        for (Long running : List.copyOf(runningTasks.keySet())) {
            if (!enabledIds.contains(running)) {
                stopLocal(running);
                haltedSources.remove(running);
                leases.release(running);
            }
        }
        haltedSources.retainAll(enabledIds);
        for (LogSource source : enabled) {
            if (isPushed(source)) {
                continue; // HTTP sources push their logs; nothing to collect or lease
            }
            if (isHalted(source)) {
                continue; // halted on a non-retryable error; resume only after update/re-test
            }
            if (!isStreaming(source.getId()) && leases.tryAcquire(source.getId())) {
                startLocal(source, null);
            }
        }
    }

    /** Renews our leases; a source whose lease we lost is now collected elsewhere. */
    @Scheduled(fixedDelayString = "${faultlens.collector.lease.heartbeat-ms:10000}")
    public void heartbeat() {
        for (Long sourceId : List.copyOf(runningTasks.keySet())) {
            if (!leases.renew(sourceId)) {
                log.info("Lease of source {} moved to another instance; stopping it here", sourceId);
                stopLocal(sourceId);
                health.forget(sourceId);
            }
        }
    }

    /**
     * (Re)starts a source after it was created, enabled or edited on this instance: takes its
     * lease from whoever holds it, so the new configuration is used from now on.
     */
    public void startSource(LogSource source) {
        startSource(source, null);
    }

    private void startSource(LogSource source, RunningTask replaced) {
        if (source.getId() == null || !source.isEnabled() || isPushed(source)) {
            return;
        }
        haltedSources.remove(source.getId());
        leases.takeOver(source.getId());
        startLocal(source, replaced);
    }

    /**
     * Resumes a previously halted enabled source after a successful manual connection test.
     */
    public void resumeIfHalted(LogSource source) {
        if (source == null || source.getId() == null || !source.isEnabled() || isPushed(source)) {
            return;
        }
        boolean wasHalted = haltedSources.remove(source.getId()) || isPersistedTerminalError(source);
        if (wasHalted && !isStreaming(source.getId())) {
            startSource(source);
        }
    }

    /**
     * Applies an edit: stops the source and, if it is enabled, starts it with the new configuration. A
     * run that reads the same target as before continues where the old one ends, unlike after a
     * {@link #stopSource} and a later {@link #startSource}, which skips what was written in between.
     */
    public void restartSource(LogSource source) {
        RunningTask replaced = source.getId() == null ? null : runningTasks.get(source.getId());
        stopSource(source);
        startSource(source, replaced);
    }

    /** Stops a source everywhere (it was disabled or deleted). */
    public void stopSource(LogSource source) {
        Long sourceId = source.getId();
        if (sourceId == null) {
            return;
        }
        haltedSources.remove(sourceId);
        stopLocal(sourceId);
        leases.revoke(sourceId);
        health.idle(source);
    }

    private boolean isHalted(LogSource source) {
        return haltedSources.contains(source.getId()) || isPersistedTerminalError(source);
    }

    private static boolean isPersistedTerminalError(LogSource source) {
        return SourceHealthReporter.ERROR.equals(source.getStatus())
                && SshAdapter.isNonRetryableError(source.getLastError());
    }

    /** Starts a source here. {@code replaced} is the stopped task it takes over from after an edit, if any. */
    private void startLocal(LogSource source, RunningTask replaced) {
        RunningTask existing = runningTasks.get(source.getId());
        if (existing != null && !existing.future().isDone()) {
            return;
        }
        runningTasks.remove(source.getId());
        LogSourceAdapter adapter = adapters.get(source.getType());
        if (adapter == null) {
            log.warn("No adapter registered for source type {}", source.getType());
            health.error(source, "Bu kaynak tipi için adaptör yok: " + source.getType());
            return;
        }
        Long sourceId = source.getId();
        // Adapters deliver one event per line; the aggregator joins multi-line events (stack traces).
        MultilineAggregator aggregator = new MultilineAggregator(event -> {
            // Tenant identity comes from the persisted source, never adapter supplied labels.
            event.setWorkspaceId(source.getWorkspaceId());
            event.setProjectId(source.getProjectId());
            Map<String, String> labels = event.getLabels() == null
                    ? new HashMap<>() : new HashMap<>(event.getLabels());
            labels.put("sourceId", sourceId.toString());
            event.setLabels(labels);
            Instant now = Instant.now();
            // In memory for the adapter (resume point on retry); persisted by flushLastSeen().
            source.setLastSeenAt(now);
            seen(source, now);
            producer.send(event);
        });
        SourceSink sink = new SourceSink() {
            @Override
            public void accept(LogEventDto event) {
                health.connected(source);
                aggregator.accept(event);
            }

            @Override
            public void error(String message) {
                if (!stopping.contains(sourceId)) {
                    if (SshAdapter.isNonRetryableError(message)) {
                        haltedSources.add(sourceId);
                    }
                    health.error(source, message);
                }
            }

            @Override
            public void error(Throwable error) {
                // A stop interrupts the adapter: that is not a failure of the source.
                if (!stopping.contains(sourceId) && !(error instanceof InterruptedException)) {
                    health.error(source, error);
                }
            }
        };
        ReadPosition position = positionFor(source, adapter, replaced);
        aggregators.put(sourceId, aggregator);
        stopping.remove(sourceId);
        health.connected(source);
        Future<?> future = executorService.submit(() -> {
            if (position != null && !position.claim()) {
                return; // replaced before it began
            }
            try {
                stream(adapter, source, sink, position);
            } catch (RuntimeException ex) {
                if (!stopping.contains(sourceId)) {
                    log.warn("Collector for source {} failed", sourceId, ex);
                    health.error(source, ex);
                }
            } finally {
                try {
                    aggregator.flush();
                } finally {
                    if (position != null) {
                        position.end(); // after the flush, so the next run's lines come after these
                    }
                }
                aggregators.remove(sourceId, aggregator);
                if (haltedSources.contains(sourceId)) {
                    leases.release(sourceId);
                }
            }
        });
        runningTasks.put(sourceId, new RunningTask(source, adapter, future, position));
    }

    private static void stream(LogSourceAdapter adapter, LogSource source, SourceSink sink, ReadPosition position) {
        if (adapter instanceof ResumableLogSourceAdapter resumable) {
            resumable.startStreaming(source, sink, position);
        } else {
            adapter.startStreaming(source, sink);
        }
    }

    /** Null for an adapter that does not know how far it has read. */
    private static ReadPosition positionFor(LogSource source, LogSourceAdapter adapter, RunningTask replaced) {
        if (!(adapter instanceof ResumableLogSourceAdapter resumable)) {
            return null;
        }
        String target = resumable.readTarget(source);
        return replaced != null && replaced.adapter() == adapter
                ? replaced.position().replacedBy(target)
                : new ReadPosition(target);
    }

    private void stopLocal(Long sourceId) {
        stopping.add(sourceId);
        RunningTask task = runningTasks.remove(sourceId);
        if (task != null) {
            task.adapter().stopStreaming(String.valueOf(sourceId));
            task.future().cancel(true);
        }
    }

    /**
     * True while the source's adapter is running on <b>this</b> instance. An enabled source whose
     * adapter returned (e.g. a LOCAL_FILE path outside the allow-list) or failed is not streaming.
     */
    public boolean isStreaming(Long sourceId) {
        RunningTask task = sourceId == null ? null : runningTasks.get(sourceId);
        return task != null && !task.future().isDone();
    }

    /** True if some instance holds the source's lease (is collecting it). */
    public boolean isCollectedAnywhere(Long sourceId) {
        return sourceId != null && (isStreaming(sourceId) || leases.ownerOf(sourceId).isPresent());
    }

    /**
     * Tests a source through its adapter.
     */
    public boolean testSource(LogSource source) {
        if (isPushed(source)) {
            return true; // nothing to connect to; the application calls us
        }
        LogSourceAdapter adapter = adapters.get(source.getType());
        return adapter != null && adapter.testConnection(source);
    }

    /**
     * Tests a source through its adapter and returns diagnostic metadata (e.g. SSH host key).
     */
    public ConnectionTestResult testSourceDetailed(LogSource source) {
        if (isPushed(source)) {
            return ConnectionTestResult.of(true);
        }
        LogSourceAdapter adapter = adapters.get(source.getType());
        if (adapter == null) {
            return ConnectionTestResult.of(false);
        }
        ConnectionTestResult detailed = adapter.testConnectionDetailed(source);
        return detailed != null ? detailed : ConnectionTestResult.of(adapter.testConnection(source));
    }

    /**
     * Sends multi-line events whose source has been quiet for a moment (the last line of a stack
     * trace has no "next line" that would close it).
     */
    @Scheduled(fixedDelay = 250)
    public void flushIdleEvents() {
        aggregators.values().forEach(MultilineAggregator::flushIfIdle);
    }

    /**
     * Persists the pending last-seen times. Runs every 10 s instead of one write per log line
     * (a busy source produced one UPDATE per event).
     */
    @Scheduled(fixedDelayString = "${faultlens.collector.last-seen-flush-ms:10000}")
    public void flushLastSeen() {
        for (Long sourceId : List.copyOf(pendingLastSeen.keySet())) {
            LastSeen seen = pendingLastSeen.remove(sourceId);
            if (seen == null) {
                continue;
            }
            try {
                TenantContext.runAs(seen.workspaceId(), seen.projectId(),
                        () -> repository.touchLastSeenAt(sourceId, seen.at()));
            } catch (RuntimeException ex) {
                // keep it for the next flush unless something newer arrived meanwhile
                pendingLastSeen.merge(sourceId, seen, LastSeen::latest);
                log.warn("Could not persist lastSeenAt for source {}", sourceId, ex);
            }
        }
    }

    /**
     * Stops all running adapters and hands their sources back (another instance takes them over
     * at its next reconcile instead of waiting for the leases to expire).
     */
    @PreDestroy
    public void shutdown() {
        List<LogSource> sources = runningTasks.values().stream().map(RunningTask::source).toList();
        for (LogSource source : sources) {
            stopLocal(source.getId());
            leases.release(source.getId());
            health.idle(source);
        }
        executorService.shutdownNow();
        flushLastSeen();
    }
}
