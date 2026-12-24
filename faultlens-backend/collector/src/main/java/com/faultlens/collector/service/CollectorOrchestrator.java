package com.faultlens.collector.service;

import com.faultlens.collector.adapter.ConnectionTestResult;
import com.faultlens.collector.adapter.LogSourceAdapter;
import com.faultlens.collector.adapter.ReadPosition;
import com.faultlens.collector.adapter.ResumableLogSourceAdapter;
import com.faultlens.collector.adapter.SourceSink;
import com.faultlens.collector.adapter.SshAdapter;
import com.faultlens.collector.kafka.LogEventProducer;
import com.faultlens.collector.mapper.SourceConfigSecrets;
import com.faultlens.collector.model.LogSource;
import com.faultlens.collector.repository.LogSourceRepository;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.tenant.DailyLineQuota;
import com.faultlens.common.tenant.HostSourcePermissions;
import com.faultlens.common.tenant.TenantContext;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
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
 *
 * <p>P11 / 21: a source that reads the server's own resources runs only while its workspace has
 * {@link HostSourcePermissions the permission}. The API refuses such sources too, but rows can be
 * older than that check, and the permission can be taken away while a source runs.
 *
 * <p>P11 / 22: each delivered event counts toward its workspace's daily lines ({@link LineUsageRecorder},
 * {@link com.faultlens.common.tenant.QuotaLines}).
 * {@link #enforceQuota()} adds the counts to the daily quota and stops the running sources of workspaces
 * that have used it up; they are handed back with a {@code QUOTA_EXCEEDED} health error (not a halt), no
 * source of such a workspace starts, and they start by themselves at a later reconcile once the UTC day
 * has changed or the limit was raised. HTTP sources are not touched here: the API refuses their requests.
 * What happens to lines written during the pause depends on the adapter: DOCKER reads again from the
 * last delivery ({@code since}), KUBERNETES from the last line it saw per pod (or the source's last
 * delivery), so those lines are read after the restart and count for the new day (up to a second of lines
 * may be read twice, as {@code since} has second precision); SSH and LOCAL_FILE continue at the end of
 * the file, so what was written in between is skipped.
 */
@Slf4j
@Service
public class CollectorOrchestrator {
    static final String TYPE_NOT_ALLOWED_MESSAGE = HostSourcePermissions.CODE_SOURCE_TYPE_NOT_ALLOWED
            + ": this workspace may not use sources of this type";
    static final String QUOTA_EXCEEDED_MESSAGE = DailyLineQuota.CODE
            + ": this workspace has used up its daily log lines; the source continues when they count again";
    static final String SECRET_UNREADABLE_MESSAGE = SourceConfigSecrets.CODE_SECRET_UNREADABLE
            + ": stored credentials could not be decrypted; re-enter them or check the encryption key";

    private final LogSourceRepository repository;
    private final LogEventProducer producer;
    private final SourceLeaseManager leases;
    private final SourceHealthReporter health;
    private final HostSourcePermissions permissions;
    private final LineUsageRecorder usage;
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
                                 SourceLeaseManager leases, SourceHealthReporter health,
                                 HostSourcePermissions permissions, LineUsageRecorder usage) {
        this.repository = repository;
        this.producer = producer;
        this.leases = leases;
        this.health = health;
        this.permissions = permissions;
        this.usage = usage;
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

    private static boolean usesHostResources(LogSource source) {
        return source.getType() != null && source.getType().usesHostResources();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        reconcile();
    }

    /**
     * Claims enabled sources that nobody collects, and stops local sources that are no longer
     * enabled (changed by another instance) or no longer permitted.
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
                handBack(running);
                haltedSources.remove(running);
            }
        }
        haltedSources.retainAll(enabledIds);
        Optional<Set<Long>> permitted = loadPermittedWorkspaces();
        Set<Long> exhausted = exhaustedWorkspaces(enabled);
        for (LogSource source : enabled) {
            if (isPushed(source)) {
                continue; // HTTP sources push their logs; nothing to collect or lease
            }
            if (!mayRun(source, permitted)) {
                continue;
            }
            if (source.isSecretUnreadable()) {
                refuseSecretUnreadableAtReconcile(source);
                continue;
            }
            if (isHalted(source)) {
                continue; // halted on a non-retryable error; resume only after update/re-test
            }
            if (isIn(exhausted, source.getWorkspaceId())) {
                refuseQuotaAtReconcile(source);
                continue;
            }
            if (!isStreaming(source.getId()) && leases.tryAcquire(source.getId())) {
                startLocal(source, null);
            }
        }
    }

    /** An immutable set does not take null: a source without a workspace is in none. */
    private static boolean isIn(Set<Long> workspaceIds, Long workspaceId) {
        return workspaceId != null && workspaceIds.contains(workspaceId);
    }

    /** One lookup for the workspaces of all sources to start or keep. */
    private Set<Long> exhaustedWorkspaces(List<LogSource> sources) {
        return usage.exhaustedAmong(sources.stream().filter(source -> !isPushed(source))
                .map(LogSource::getWorkspaceId).filter(Objects::nonNull).collect(Collectors.toSet()));
    }

    /**
     * One query for all sources; empty when it failed, so nobody's permission is known. Workspaces are
     * readable without a scope, so this needs no system scope.
     */
    private Optional<Set<Long>> loadPermittedWorkspaces() {
        try {
            return Optional.of(permissions.permittedWorkspaceIds());
        } catch (RuntimeException ex) {
            log.warn("Could not load which workspaces may use host sources; starting none of them now", ex);
            return Optional.empty();
        }
    }

    /**
     * Whether reconcile may start the source now. Stops it if it runs here without the permission.
     * While the permissions are unknown nothing that needs them starts, but what runs goes on: a
     * short database error must not interrupt the collection.
     */
    private boolean mayRun(LogSource source, Optional<Set<Long>> permitted) {
        if (permitted.isEmpty()) {
            return !usesHostResources(source);
        }
        // A source without a workspace has no permission (and an immutable set does not take null).
        if (source.getWorkspaceId() != null && permitted.get().contains(source.getWorkspaceId())) {
            return true;
        }
        if (usesHostResources(source)) {
            refuse(source);
            return false;
        }
        RunningTask task = runningTasks.get(source.getId());
        if (task != null && task.adapter().mayReachInternalNetwork(String.valueOf(source.getId()))) {
            // Connected when the workspace had the permission, so nobody checked the target. The next
            // reconcile connects it again, now with the check.
            handBack(source.getId());
            return false;
        }
        return true;
    }

    /**
     * Stops a source whose workspace may not have it and says so in its health, unless the row says
     * so already. Not a halt: it starts by itself once the workspace has the permission.
     */
    private void refuse(LogSource source) {
        RunningTask task = runningTasks.get(source.getId());
        if (task != null && !task.adapter().getType().usesHostResources()) {
            return; // edited to an allowed type since this row was read
        }
        refuse(source, TYPE_NOT_ALLOWED_MESSAGE, "may not use " + source.getType() + " sources");
    }

    /**
     * Same for a workspace that has used up its daily lines: it starts again by itself when they count
     * again. Written every time ({@code SourceHealthReporter} does not repeat what it already wrote): the
     * entity of a running source still says what it said when it was started.
     */
    private void refuseQuota(LogSource source) {
        refuse(source, QUOTA_EXCEEDED_MESSAGE, "has used up its daily log lines", true);
    }

    /**
     * Reconcile looks at every source, also at those another instance runs: that one stops them and writes
     * the error, and a status written from here could hide its "connected" after the limit was raised. So
     * only a source that runs here, or that nobody holds, is written; the row says what is written already.
     */
    private void refuseQuotaAtReconcile(LogSource source) {
        Optional<String> holder = leases.ownerOf(source.getId());
        boolean elsewhere = holder.isPresent() && !holder.get().equals(leases.instanceId());
        if (!runningTasks.containsKey(source.getId()) && elsewhere) {
            return;
        }
        refuse(source, QUOTA_EXCEEDED_MESSAGE, "has used up its daily log lines", false);
    }

    /**
     * Stops a source whose stored credentials could not be decrypted and records
     * {@value SourceConfigSecrets#CODE_SECRET_UNREADABLE} on its health card without affecting any
     * other source. Not a halt: once the key is restored or the credentials are re-entered, it starts.
     */
    private void refuseSecretUnreadable(LogSource source) {
        refuse(source, SECRET_UNREADABLE_MESSAGE, "has unreadable stored credentials", true);
    }

    private void refuseSecretUnreadableAtReconcile(LogSource source) {
        Optional<String> holder = leases.ownerOf(source.getId());
        boolean elsewhere = holder.isPresent() && !holder.get().equals(leases.instanceId());
        if (!runningTasks.containsKey(source.getId()) && elsewhere) {
            return;
        }
        refuse(source, SECRET_UNREADABLE_MESSAGE, "has unreadable stored credentials", false);
    }

    private void refuse(LogSource source, String message, String reason) {
        refuse(source, message, reason, false);
    }

    private void refuse(LogSource source, String message, String reason, boolean always) {
        if (runningTasks.containsKey(source.getId())) {
            log.info("Workspace {} {}; stopping source {}", source.getWorkspaceId(), reason, source.getId());
            handBack(source.getId());
        }
        if (always) {
            health.error(source, message);
        } else if (!SourceHealthReporter.ERROR.equals(source.getStatus())
                || !Objects.equals(message, source.getLastError())) {
            health.forget(source.getId()); // the row may have been written by another instance since
            health.error(source, message);
        }
    }

    /** Stops a source here and gives its lease back. */
    private void handBack(Long sourceId) {
        stopLocal(sourceId);
        leases.release(sourceId);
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
     * lease from whoever holds it, so the new configuration is used from now on. A source whose
     * workspace may not have it does not start.
     */
    public void startSource(LogSource source) {
        startSource(source, null);
    }

    private void startSource(LogSource source, RunningTask replaced) {
        if (source.getId() == null || !source.isEnabled() || isPushed(source)) {
            return;
        }
        if (usesHostResources(source) && !permissions.allowed(source.getWorkspaceId())) {
            refuse(source);
            return;
        }
        if (source.isSecretUnreadable()) {
            refuseSecretUnreadable(source);
            return;
        }
        if (source.getWorkspaceId() != null
                && usage.exhaustedAmong(Set.of(source.getWorkspaceId())).contains(source.getWorkspaceId())) {
            refuseQuota(source);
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

    /**
     * Stops every running source of a soft-deleted workspace on this instance immediately (P11 / 23).
     * Other instances stop theirs on the next {@link #reconcile()} pass because the sources were
     * disabled and the workspace is marked deleted.
     */
    public void stopWorkspaceSources(long workspaceId) {
        for (RunningTask task : List.copyOf(runningTasks.values())) {
            if (Long.valueOf(workspaceId).equals(task.source().getWorkspaceId())) {
                Long sourceId = task.source().getId();
                if (sourceId != null) {
                    haltedSources.remove(sourceId);
                    stopLocal(sourceId);
                    leases.revoke(sourceId);
                    health.forget(sourceId);
                }
            }
        }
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
            // A line that Kafka did not take is not used up; the callback only bumps a counter.
            producer.send(event).whenComplete((result, error) -> {
                if (error == null) {
                    usage.count(source.getWorkspaceId(), event);
                }
            });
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
     * Adds the delivered lines to the daily quota and stops the running sources of workspaces that have
     * used it up. The health error is written after the stop, so a late "connected" of the stopping
     * adapter cannot hide it for long: the next reconcile writes it again.
     */
    @Scheduled(fixedDelayString = "${faultlens.collector.quota-flush-ms:2000}")
    public void enforceQuota() {
        usage.flush();
        // Not the halted ones (their error stays in the row) and not those whose task has ended.
        List<RunningTask> running = runningTasks.values().stream()
                .filter(task -> !task.future().isDone() && !haltedSources.contains(task.source().getId())).toList();
        Set<Long> workspaces = running.stream().map(task -> task.source().getWorkspaceId())
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Set<Long> exhausted = usage.exhaustedAmong(workspaces);
        if (exhausted.isEmpty()) {
            return;
        }
        for (RunningTask task : running) {
            if (isIn(exhausted, task.source().getWorkspaceId())) {
                refuseQuota(task.source());
            }
        }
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
        usage.flush();
        flushLastSeen();
    }
}
