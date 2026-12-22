package com.faultlens.collector.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

import com.faultlens.collector.adapter.LogSourceAdapter;
import com.faultlens.collector.kafka.LogEventProducer;
import com.faultlens.collector.model.LogSource;
import com.faultlens.collector.repository.LogSourceRepository;
import com.faultlens.common.enums.LogSourceType;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.tenant.DailyLineQuota;
import com.faultlens.common.tenant.HostSourcePermissions;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.dao.DataAccessResourceFailureException;

class CollectorOrchestratorTest {
    private LogSourceRepository repository;
    private LogEventProducer producer;
    private LogSourceAdapter mockAdapter;
    private CollectorOrchestrator orchestrator;
    private SourceLeaseManager leases;
    private SourceHealthReporter health;
    private HostSourcePermissions permissions;
    private DailyLineQuota quota;
    private LineUsageRecorder usage;

    @BeforeEach
    void setUp() {
        repository = mock(LogSourceRepository.class);
        producer = mock(LogEventProducer.class);
        mockAdapter = mock(LogSourceAdapter.class);
        when(producer.send(any())).thenReturn(java.util.concurrent.CompletableFuture.completedFuture(null));
        when(mockAdapter.getType()).thenReturn(LogSourceType.SSH);
        
        leases = mock(SourceLeaseManager.class);
        health = mock(SourceHealthReporter.class);
        when(leases.tryAcquire(anyLong())).thenReturn(true);
        when(leases.renew(anyLong())).thenReturn(true);
        permissions = mock(HostSourcePermissions.class);
        quota = mock(DailyLineQuota.class);
        usage = new LineUsageRecorder(quota);
        orchestrator = new CollectorOrchestrator(repository, producer, List.of(mockAdapter), leases, health, permissions, usage);
    }

    @Test
    void startSourceIgnoresDisabledSource() {
        LogSource source = new LogSource();
        source.setId(1L);
        source.setEnabled(false);
        source.setType(LogSourceType.SSH);

        orchestrator.startSource(source);

        verify(mockAdapter, never()).startStreaming(any(), any());
    }

    @Test
    void startSourceIgnoresNullId() {
        LogSource source = new LogSource();
        source.setId(null);
        source.setEnabled(true);
        source.setType(LogSourceType.SSH);

        orchestrator.startSource(source);

        verify(mockAdapter, never()).startStreaming(any(), any());
    }

    @Test
    void startSourceSubmitsStreamingTask() throws InterruptedException {
        LogSource source = new LogSource();
        source.setId(1L);
        source.setEnabled(true);
        source.setType(LogSourceType.SSH);

        orchestrator.startSource(source);
        
        // Wait a short time for executor to process
        Thread.sleep(50);

        verify(mockAdapter).startStreaming(eq(source), any());
    }

    @Test
    void stopSourceCancelsTaskAndCallsAdapter() {
        LogSource source = new LogSource();
        source.setId(1L);
        source.setEnabled(true);
        source.setType(LogSourceType.SSH);

        // Start source to create running task
        orchestrator.startSource(source);
        
        // Stop source
        orchestrator.stopSource(source);

        verify(mockAdapter).stopStreaming("1");
    }

    @Test
    void testSourceDelegatesToAdapter() {
        LogSource source = new LogSource();
        source.setId(1L);
        source.setType(LogSourceType.SSH);

        when(mockAdapter.testConnection(source)).thenReturn(true);

        boolean result = orchestrator.testSource(source);

        assertThat(result).isTrue();
        verify(mockAdapter).testConnection(source);
    }

    // ── P08: leases, so several instances never collect the same source ──

    /** Adapter that blocks like a real stream until it is stopped. */
    private void adapterBlocksUntilStopped() {
        doAnswer(inv -> {
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            return null;
        }).when(mockAdapter).startStreaming(any(), any());
    }

    @Test
    void reconcileStartsOnlyTheSourcesThisInstanceWinsTheLeaseFor() {
        adapterBlocksUntilStopped();
        LogSource mine = enabledSource(1L);
        LogSource theirs = enabledSource(2L);
        when(repository.findByEnabledTrue()).thenReturn(List.of(mine, theirs));
        when(leases.tryAcquire(2L)).thenReturn(false); // another instance collects it

        orchestrator.reconcile();

        verify(mockAdapter, timeout(1000)).startStreaming(eq(mine), any());
        verify(mockAdapter, after(200).never()).startStreaming(eq(theirs), any());
        assertThat(orchestrator.isStreaming(1L)).isTrue();
        assertThat(orchestrator.isStreaming(2L)).isFalse();
        orchestrator.shutdown();
    }

    /** The database already has the new type by then; the stream that runs is the one to stop. */
    @Test
    void stoppingUsesTheAdapterThatRunsTheSource() {
        adapterBlocksUntilStopped();
        LogSource source = enabledSource(1L);
        orchestrator.startSource(source);
        source.setType(LogSourceType.DOCKER);

        orchestrator.stopSource(source);

        verify(mockAdapter).stopStreaming("1");
        assertThat(orchestrator.isStreaming(1L)).isFalse();
    }

    @Test
    void aSourceWhoseLeaseWasTakenOverStopsHere() {
        adapterBlocksUntilStopped();
        LogSource source = enabledSource(1L);
        orchestrator.startSource(source);
        verify(leases).takeOver(1L);

        when(leases.renew(1L)).thenReturn(false); // edited on another instance
        orchestrator.heartbeat();

        verify(mockAdapter).stopStreaming("1");
        assertThat(orchestrator.isStreaming(1L)).isFalse();
    }

    @Test
    void reconcileStopsSourcesDisabledElsewhereAndHandsBackTheLease() {
        adapterBlocksUntilStopped();
        LogSource source = enabledSource(1L);
        when(repository.findByEnabledTrue()).thenReturn(List.of(source));
        orchestrator.reconcile();
        verify(mockAdapter, timeout(1000)).startStreaming(eq(source), any());

        when(repository.findByEnabledTrue()).thenReturn(List.of());
        orchestrator.reconcile();

        verify(mockAdapter).stopStreaming("1");
        verify(leases).release(1L);
    }

    @Test
    void adapterErrorsAreReportedAsSourceHealth() {
        doAnswer(inv -> {
            com.faultlens.collector.adapter.SourceSink sink = inv.getArgument(1);
            sink.error("connection refused");
            throw new IllegalStateException("gave up");
        }).when(mockAdapter).startStreaming(any(), any());

        LogSource source = enabledSource(1L);
        orchestrator.startSource(source);

        verify(health, timeout(1000)).error(source, "connection refused");
        verify(health, timeout(1000)).error(eq(source), any(IllegalStateException.class));
    }

    // ── lastSeenAt is batched (P06): no write per log line, no whole-entity save ──

    @Test
    void eventsAreForwardedWithoutAWritePerEventAndFlushedOncePerSource() throws Exception {
        LogSource source = enabledSource(1L);
        CountDownLatch delivered = new CountDownLatch(1);
        doAnswer(inv -> {
            Consumer<LogEventDto> onEvent = inv.getArgument(1);
            for (int i = 0; i < 50; i++) {
                onEvent.accept(LogEventDto.builder().message("line " + i).build());
            }
            delivered.countDown();
            return null;
        }).when(mockAdapter).startStreaming(eq(source), any());

        orchestrator.startSource(source);
        assertThat(delivered.await(5, TimeUnit.SECONDS)).isTrue();

        // the last line is sent when the stream ends (multi-line aggregator flush)
        verify(producer, timeout(2000).times(50)).send(any());
        verify(repository, never()).save(any());
        verify(repository, never()).touchLastSeenAt(anyLong(), any());
        assertThat(source.getLastSeenAt()).as("kept in memory as the adapter's resume point").isNotNull();

        orchestrator.flushLastSeen();
        orchestrator.flushLastSeen(); // nothing new → no second write

        verify(repository, times(1)).touchLastSeenAt(eq(1L), eq(source.getLastSeenAt()));
    }

    @Test
    void failedFlushIsRetriedOnTheNextOne() throws Exception {
        LogSource source = enabledSource(2L);
        CountDownLatch delivered = new CountDownLatch(1);
        doAnswer(inv -> {
            Consumer<LogEventDto> onEvent = inv.getArgument(1);
            onEvent.accept(LogEventDto.builder().message("x").build());
            delivered.countDown();
            return null;
        }).when(mockAdapter).startStreaming(eq(source), any());
        when(repository.touchLastSeenAt(eq(2L), any()))
                .thenThrow(new IllegalStateException("db down"))
                .thenReturn(1);

        orchestrator.startSource(source);
        assertThat(delivered.await(5, TimeUnit.SECONDS)).isTrue();
        verify(producer, timeout(2000)).send(any());
        orchestrator.flushLastSeen();
        orchestrator.flushLastSeen();

        verify(repository, times(2)).touchLastSeenAt(eq(2L), any(Instant.class));
    }

    @Test
    void reconcileSkipsHaltedSshSourcesUntilUpdatedOrRetested() {
        doAnswer(inv -> {
            com.faultlens.collector.adapter.SourceSink sink = inv.getArgument(1);
            sink.error("HOST_KEY_MISMATCH: server host key does not match the confirmed fingerprint");
            return null;
        }).when(mockAdapter).startStreaming(any(), any());

        LogSource source = enabledSource(9L);
        when(repository.findByEnabledTrue()).thenReturn(List.of(source));

        orchestrator.startSource(source);
        verify(mockAdapter, timeout(1000).times(1)).startStreaming(eq(source), any());
        verify(leases, timeout(1000)).release(9L);

        // Subsequent reconcile must not restart a halted source.
        orchestrator.reconcile();
        verify(mockAdapter, after(150).times(1)).startStreaming(eq(source), any());

        // Successful manual re-test resumes collection.
        adapterBlocksUntilStopped();
        orchestrator.resumeIfHalted(source);
        verify(mockAdapter, timeout(1000).times(2)).startStreaming(eq(source), any());
        orchestrator.shutdown();
    }

    // ── P11 / 21: host sources run only in workspaces that may have them ──

    private static final long WORKSPACE = 4L;

    /** The collector with an adapter for {@code type} only; it blocks like a real stream. */
    private void collectorFor(LogSourceType type) {
        when(mockAdapter.getType()).thenReturn(type);
        adapterBlocksUntilStopped();
        orchestrator = new CollectorOrchestrator(repository, producer, List.of(mockAdapter), leases, health, permissions, usage);
    }

    private LogSource enabledSource(Long id, LogSourceType type) {
        LogSource source = enabledSource(id);
        source.setType(type);
        return source;
    }

    private void permit(Long... workspaces) {
        reset(permissions);
        when(permissions.permittedWorkspaceIds()).thenReturn(Set.of(workspaces));
        when(permissions.allowed(any())).thenAnswer(inv -> Set.of(workspaces).contains(
                inv.<Long>getArgument(0) == null ? -1L : inv.<Long>getArgument(0)));
    }

    @ParameterizedTest
    @EnumSource(value = LogSourceType.class, names = {"DOCKER", "LOCAL_FILE", "KUBERNETES"})
    void aHostSourceOfAWorkspaceWithoutPermissionNeverStarts(LogSourceType type) {
        collectorFor(type);
        permit(5L); // another workspace
        LogSource source = enabledSource(1L, type);
        LogSource orphan = enabledSource(2L, type);
        orphan.setWorkspaceId(null);
        when(repository.findByEnabledTrue()).thenReturn(List.of(source, orphan));

        orchestrator.onReady();
        orchestrator.startSource(source);
        orchestrator.startSource(orphan);
        source.setStatus(SourceHealthReporter.ERROR);
        source.setLastError("HOST_KEY_MISMATCH: an older terminal error");
        orchestrator.resumeIfHalted(source);

        verify(mockAdapter, after(150).never()).startStreaming(any(), any());
        assertThat(orchestrator.isStreaming(1L)).isFalse();
        verify(leases, never()).tryAcquire(anyLong());
        verify(leases, never()).takeOver(anyLong());
        verify(health, atLeastOnce()).error(source, CollectorOrchestrator.TYPE_NOT_ALLOWED_MESSAGE);
        assertThat(CollectorOrchestrator.TYPE_NOT_ALLOWED_MESSAGE).startsWith("SOURCE_TYPE_NOT_ALLOWED:");
    }

    @Test
    void theRefusalIsWrittenOnceAndTheSourceStartsByItselfOncePermitted() {
        collectorFor(LogSourceType.LOCAL_FILE);
        permit();
        LogSource source = enabledSource(1L, LogSourceType.LOCAL_FILE);
        when(repository.findByEnabledTrue()).thenReturn(List.of(source));

        orchestrator.reconcile();
        // what the row says from now on
        source.setStatus(SourceHealthReporter.ERROR);
        source.setLastError(CollectorOrchestrator.TYPE_NOT_ALLOWED_MESSAGE);
        orchestrator.reconcile();
        orchestrator.reconcile();

        verify(health, times(1)).error(source, CollectorOrchestrator.TYPE_NOT_ALLOWED_MESSAGE);
        verify(mockAdapter, never()).startStreaming(any(), any());

        permit(WORKSPACE);
        orchestrator.reconcile();

        verify(mockAdapter, timeout(1000)).startStreaming(eq(source), any());
        orchestrator.shutdown();
    }

    @Test
    void aRunningHostSourceStopsWhenThePermissionIsTakenAway() {
        collectorFor(LogSourceType.DOCKER);
        permit(WORKSPACE);
        LogSource source = enabledSource(1L, LogSourceType.DOCKER);
        when(repository.findByEnabledTrue()).thenReturn(List.of(source));
        orchestrator.startSource(source);
        verify(mockAdapter, timeout(1000)).startStreaming(eq(source), any());
        orchestrator.reconcile();
        assertThat(orchestrator.isStreaming(1L)).as("permitted").isTrue();

        permit();
        orchestrator.reconcile();

        verify(mockAdapter).stopStreaming("1");
        assertThat(orchestrator.isStreaming(1L)).isFalse();
        verify(leases).release(1L);
        verify(health).error(source, CollectorOrchestrator.TYPE_NOT_ALLOWED_MESSAGE);
    }

    @Test
    void whilePermissionsCannotBeReadNoHostSourceStartsButRunningOnesGoOn() {
        collectorFor(LogSourceType.DOCKER);
        permit(WORKSPACE);
        LogSource running = enabledSource(1L, LogSourceType.DOCKER);
        LogSource waiting = enabledSource(2L, LogSourceType.DOCKER);
        orchestrator.startSource(running);
        verify(mockAdapter, timeout(1000)).startStreaming(eq(running), any());

        reset(permissions);
        when(permissions.permittedWorkspaceIds()).thenThrow(new DataAccessResourceFailureException("db down"));
        when(repository.findByEnabledTrue()).thenReturn(List.of(running, waiting));
        orchestrator.reconcile();

        verify(mockAdapter, after(150).never()).startStreaming(eq(waiting), any());
        assertThat(orchestrator.isStreaming(1L)).isTrue();
        verify(mockAdapter, never()).stopStreaming(any());
        verify(health, never()).error(any(), anyString());

        permit(WORKSPACE);
        orchestrator.reconcile();
        verify(mockAdapter, timeout(1000)).startStreaming(eq(waiting), any());
        orchestrator.shutdown();
    }

    @Test
    void thePermissionsAreLoadedOncePerReconcile() {
        collectorFor(LogSourceType.DOCKER);
        when(permissions.permittedWorkspaceIds()).thenReturn(Set.of(WORKSPACE));
        when(repository.findByEnabledTrue()).thenReturn(List.of(enabledSource(1L, LogSourceType.DOCKER),
                enabledSource(2L, LogSourceType.DOCKER), enabledSource(3L, LogSourceType.DOCKER)));

        orchestrator.reconcile();

        verify(mockAdapter, timeout(1000).times(3)).startStreaming(any(), any());
        verify(permissions, times(1)).permittedWorkspaceIds();
        verify(permissions, never()).allowed(any());
        orchestrator.shutdown();
    }

    /** Not while the permission is unknown: nothing starts, and the caller learns that it failed. */
    @Test
    void startingAHostSourceFailsWhenThePermissionCannotBeRead() {
        collectorFor(LogSourceType.DOCKER);
        when(permissions.allowed(WORKSPACE)).thenThrow(new DataAccessResourceFailureException("db down"));

        assertThatThrownBy(() -> orchestrator.startSource(enabledSource(1L, LogSourceType.DOCKER)))
                .isInstanceOf(DataAccessResourceFailureException.class);

        verify(mockAdapter, after(150).never()).startStreaming(any(), any());
        assertThat(orchestrator.isStreaming(1L)).isFalse();
        verify(leases, never()).takeOver(anyLong());
        verify(health, never()).connected(any());
    }

    /** Other sources do not need the permission to start; SSH targets are checked by their adapter. */
    @Test
    void startingAnSshSourceDoesNotAskForThePermission() {
        adapterBlocksUntilStopped();
        when(permissions.allowed(any())).thenThrow(new DataAccessResourceFailureException("db down"));

        orchestrator.startSource(enabledSource(1L));

        verify(mockAdapter, timeout(1000)).startStreaming(any(), any());
        orchestrator.shutdown();
    }

    /**
     * Granted, connected and withdrawn between two reconciles: no reconcile ever saw the permission, only
     * the adapter knows that the target was not checked.
     */
    @Test
    void anSshSourceWithAnUncheckedTargetReconnectsWhenItsWorkspaceHasNoPermission() {
        adapterBlocksUntilStopped();
        permit();
        LogSource source = enabledSource(1L);
        when(repository.findByEnabledTrue()).thenReturn(List.of(source));
        orchestrator.startSource(source);
        verify(mockAdapter, timeout(1000)).startStreaming(eq(source), any());
        when(mockAdapter.mayReachInternalNetwork("1")).thenReturn(true);

        orchestrator.reconcile();
        verify(mockAdapter).stopStreaming("1");
        verify(leases).release(1L);
        assertThat(orchestrator.isStreaming(1L)).isFalse();

        when(mockAdapter.mayReachInternalNetwork("1")).thenReturn(false);
        orchestrator.reconcile();
        verify(mockAdapter, timeout(1000).times(2)).startStreaming(eq(source), any());
        orchestrator.reconcile();
        verify(mockAdapter, times(1)).stopStreaming("1");
        assertThat(orchestrator.isStreaming(1L)).isTrue();
        verify(health, never()).error(any(), anyString());
        orchestrator.shutdown();
    }

    @Test
    void anSshSourceWithAnUncheckedTargetGoesOnWhilePermittedOrWhileThatIsUnknown() {
        adapterBlocksUntilStopped();
        permit(WORKSPACE);
        LogSource source = enabledSource(1L);
        when(repository.findByEnabledTrue()).thenReturn(List.of(source));
        when(mockAdapter.mayReachInternalNetwork("1")).thenReturn(true);
        orchestrator.reconcile();
        verify(mockAdapter, timeout(1000)).startStreaming(eq(source), any());

        orchestrator.reconcile();
        reset(permissions);
        when(permissions.permittedWorkspaceIds()).thenThrow(new DataAccessResourceFailureException("db down"));
        orchestrator.reconcile();

        verify(mockAdapter, never()).stopStreaming(any());
        orchestrator.shutdown();
    }

    /** With checked targets only (always so without the global flag) a withdrawal interrupts nothing. */
    @Test
    void anSshSourceWithACheckedTargetGoesOnWhenThePermissionIsTakenAway() {
        adapterBlocksUntilStopped();
        permit(WORKSPACE);
        LogSource source = enabledSource(1L);
        when(repository.findByEnabledTrue()).thenReturn(List.of(source));
        orchestrator.reconcile();
        verify(mockAdapter, timeout(1000)).startStreaming(eq(source), any());

        permit();
        orchestrator.reconcile();

        verify(mockAdapter, never()).stopStreaming(any());
        assertThat(orchestrator.isStreaming(1L)).isTrue();
        orchestrator.shutdown();
    }

    /** Reconcile read the row before an edit that turned the source from DOCKER into SSH. */
    @Test
    void aStaleRowDoesNotStopASourceThatWasJustChangedToAnAllowedType() {
        adapterBlocksUntilStopped(); // an SSH adapter
        permit();
        LogSource edited = enabledSource(1L);
        orchestrator.startSource(edited);
        verify(mockAdapter, timeout(1000)).startStreaming(eq(edited), any());
        when(repository.findByEnabledTrue()).thenReturn(List.of(enabledSource(1L, LogSourceType.DOCKER)));

        orchestrator.reconcile();

        verify(mockAdapter, never()).stopStreaming(any());
        assertThat(orchestrator.isStreaming(1L)).isTrue();
        verify(health, never()).error(any(), anyString());
        orchestrator.shutdown();
    }

    private static LogSource enabledSource(Long id) {
        LogSource source = new LogSource();
        source.setId(id);
        source.setWorkspaceId(4L);
        source.setProjectId(6L);
        source.setEnabled(true);
        source.setType(LogSourceType.SSH);
        return source;
    }

    // ── P11 / 22: sources of a workspace stop when its daily lines are used up ──

    private static final long OTHER_WORKSPACE = 9L;

    /** Which workspaces the quota calls used up, whatever the caller asks about. */
    private void exhausted(Long... workspaces) {
        reset(quota);
        when(quota.exhausted(any())).thenAnswer(inv -> {
            Set<Long> asked = new java.util.HashSet<>(inv.<Set<Long>>getArgument(0));
            asked.retainAll(Set.of(workspaces));
            return asked;
        });
    }

    private LogSource sourceOf(Long id, long workspace) {
        LogSource source = enabledSource(id);
        source.setWorkspaceId(workspace);
        return source;
    }

    @Test
    void aWorkspaceWithoutLinesLeftLosesItsRunningSourcesAndNobodyElse() {
        adapterBlocksUntilStopped();
        LogSource used = sourceOf(1L, WORKSPACE);
        LogSource other = sourceOf(2L, OTHER_WORKSPACE);
        orchestrator.startSource(used);
        orchestrator.startSource(other);
        verify(mockAdapter, timeout(1000).times(2)).startStreaming(any(), any());

        exhausted(WORKSPACE);
        orchestrator.enforceQuota();

        verify(mockAdapter).stopStreaming("1");
        verify(mockAdapter, never()).stopStreaming("2");
        assertThat(orchestrator.isStreaming(1L)).isFalse();
        assertThat(orchestrator.isStreaming(2L)).isTrue();
        verify(leases).release(1L);
        verify(health).error(used, CollectorOrchestrator.QUOTA_EXCEEDED_MESSAGE);
        assertThat(CollectorOrchestrator.QUOTA_EXCEEDED_MESSAGE).startsWith("QUOTA_EXCEEDED:");
        orchestrator.shutdown();
    }

    @Test
    void noSourceOfAWorkspaceWithoutLinesLeftStartsAndTheErrorIsWrittenOnce() {
        adapterBlocksUntilStopped();
        exhausted(WORKSPACE);
        LogSource first = sourceOf(1L, WORKSPACE);
        LogSource second = sourceOf(2L, WORKSPACE);
        when(repository.findByEnabledTrue()).thenReturn(List.of(first, second));

        orchestrator.reconcile();
        for (LogSource source : List.of(first, second)) {
            source.setStatus(SourceHealthReporter.ERROR); // what the row says from now on
            source.setLastError(CollectorOrchestrator.QUOTA_EXCEEDED_MESSAGE);
        }
        orchestrator.reconcile();
        // One lookup per reconcile for all workspaces, not one per source.
        verify(quota, times(2)).exhausted(Set.of(WORKSPACE));
        orchestrator.startSource(first);

        verify(mockAdapter, after(150).never()).startStreaming(any(), any());
        verify(leases, never()).tryAcquire(anyLong());
        verify(leases, never()).takeOver(anyLong());
        verify(health, times(2)).error(first, CollectorOrchestrator.QUOTA_EXCEEDED_MESSAGE); // reconcile, and the start that was asked for
        verify(health, times(1)).error(second, CollectorOrchestrator.QUOTA_EXCEEDED_MESSAGE);
        orchestrator.shutdown();
    }

    @Test
    void aStoppedSourceStartsByItselfWhenTheDayChangesOrTheLimitIsRaised() {
        adapterBlocksUntilStopped();
        LogSource source = sourceOf(1L, WORKSPACE);
        when(repository.findByEnabledTrue()).thenReturn(List.of(source));
        orchestrator.startSource(source);
        verify(mockAdapter, timeout(1000)).startStreaming(eq(source), any());
        exhausted(WORKSPACE);
        orchestrator.enforceQuota();
        assertThat(orchestrator.isStreaming(1L)).isFalse();
        source.setStatus(SourceHealthReporter.ERROR);
        source.setLastError(CollectorOrchestrator.QUOTA_EXCEEDED_MESSAGE);

        orchestrator.reconcile();
        verify(mockAdapter, times(1)).startStreaming(any(), any());

        exhausted(); // a new day, or a higher limit
        orchestrator.reconcile();

        verify(mockAdapter, timeout(1000).times(2)).startStreaming(eq(source), any());
        assertThat(orchestrator.isStreaming(1L)).isTrue();
        orchestrator.shutdown();
    }

    @Test
    void whenTheQuotaCannotBeReadEverySourceKeepsRunning() {
        adapterBlocksUntilStopped();
        when(quota.exhausted(any())).thenThrow(new IllegalStateException("redis down"));
        LogSource source = sourceOf(1L, WORKSPACE);
        when(repository.findByEnabledTrue()).thenReturn(List.of(source));
        orchestrator.startSource(source);
        verify(mockAdapter, timeout(1000)).startStreaming(eq(source), any());

        orchestrator.enforceQuota();
        orchestrator.reconcile();

        assertThat(orchestrator.isStreaming(1L)).isTrue();
        verify(mockAdapter, never()).stopStreaming(any());
        verify(health, never()).error(any(), anyString());
        orchestrator.shutdown();
    }

    @Test
    void deliveredEventsAreCountedPerWorkspaceAndAddedByTheFlush() {
        LogSource source = sourceOf(1L, WORKSPACE);
        doAnswer(inv -> {
            com.faultlens.collector.adapter.SourceSink sink = inv.getArgument(1);
            for (int i = 0; i < 3; i++) {
                sink.accept(LogEventDto.builder().message("line " + i).rawLine("line " + i)
                        .timestamp(Instant.now()).build());
            }
            return null;
        }).when(mockAdapter).startStreaming(any(), any());

        orchestrator.startSource(source);
        verify(producer, timeout(2000).atLeast(2)).send(any());
        orchestrator.flushIdleEvents();
        orchestrator.shutdown(); // flushes the counts too

        verify(quota, timeout(2000)).add(eq(WORKSPACE), any(java.time.LocalDate.class), anyLong());
    }

    @Test
    void manualConnectionTestsDoNotAskTheQuota() {
        exhausted(WORKSPACE);
        when(mockAdapter.testConnection(any())).thenReturn(true);

        assertThat(orchestrator.testSource(sourceOf(1L, WORKSPACE))).isTrue();

        verifyNoInteractions(quota);
    }

    @Test
    void aHaltedSourceKeepsItsOwnErrorAndIsNotTouchedByTheQuota() {
        doAnswer(inv -> {
            com.faultlens.collector.adapter.SourceSink sink = inv.getArgument(1);
            sink.error("HOST_KEY_MISMATCH: server host key does not match the confirmed fingerprint");
            return null;
        }).when(mockAdapter).startStreaming(any(), any());
        LogSource source = sourceOf(1L, WORKSPACE);
        orchestrator.startSource(source);
        verify(leases, timeout(1000)).release(1L);
        exhausted(WORKSPACE);

        orchestrator.enforceQuota();

        verify(health, never()).error(source, CollectorOrchestrator.QUOTA_EXCEEDED_MESSAGE);
    }

    @Test
    void everyExhaustionIsWrittenAgainAfterAResume() {
        adapterBlocksUntilStopped();
        LogSource source = sourceOf(1L, WORKSPACE);
        when(repository.findByEnabledTrue()).thenReturn(List.of(source));
        orchestrator.startSource(source);
        verify(mockAdapter, timeout(1000)).startStreaming(eq(source), any());
        exhausted(WORKSPACE);
        orchestrator.enforceQuota();
        exhausted();
        orchestrator.reconcile();
        verify(mockAdapter, timeout(1000).times(2)).startStreaming(eq(source), any());
        exhausted(WORKSPACE);

        orchestrator.enforceQuota();

        // The entity still says what it said at the first start; the second stop is written all the same.
        verify(health, times(2)).error(source, CollectorOrchestrator.QUOTA_EXCEEDED_MESSAGE);
        orchestrator.shutdown();
    }

    @Test
    void editingAPausedSourceWritesTheQuotaErrorAgain() {
        exhausted(WORKSPACE);
        LogSource source = sourceOf(1L, WORKSPACE);
        source.setStatus(SourceHealthReporter.IDLE);

        orchestrator.restartSource(source);

        verify(health).error(source, CollectorOrchestrator.QUOTA_EXCEEDED_MESSAGE);
    }

    @Test
    void aSourceAnotherInstanceHoldsIsLeftToThatInstanceAtReconcile() {
        adapterBlocksUntilStopped();
        exhausted(WORKSPACE);
        when(leases.instanceId()).thenReturn("me");
        when(leases.ownerOf(1L)).thenReturn(java.util.Optional.of("someone-else"));
        when(leases.ownerOf(2L)).thenReturn(java.util.Optional.empty());
        LogSource elsewhere = sourceOf(1L, WORKSPACE);
        LogSource nobodys = sourceOf(2L, WORKSPACE);
        when(repository.findByEnabledTrue()).thenReturn(List.of(elsewhere, nobodys));

        orchestrator.reconcile();

        verify(health, never()).error(eq(elsewhere), anyString());
        verify(health).error(nobodys, CollectorOrchestrator.QUOTA_EXCEEDED_MESSAGE);
    }

    @Test
    void lineKafkaDidNotTakeIsNotCounted() {
        when(producer.send(any())).thenReturn(java.util.concurrent.CompletableFuture
                .failedFuture(new IllegalStateException("kafka down")));
        doAnswer(inv -> {
            com.faultlens.collector.adapter.SourceSink sink = inv.getArgument(1);
            for (int i = 0; i < 3; i++) {
                sink.accept(LogEventDto.builder().message("line " + i).rawLine("line " + i)
                        .timestamp(Instant.now()).build());
            }
            return null;
        }).when(mockAdapter).startStreaming(any(), any());

        orchestrator.startSource(sourceOf(1L, WORKSPACE));
        verify(producer, timeout(2000).atLeast(2)).send(any());
        orchestrator.flushIdleEvents();
        orchestrator.shutdown();

        verify(quota, never()).add(anyLong(), any(), anyLong());
    }

    // ── P11 / 22A: unreadable stored credentials never start and do not affect other sources ──

    @Test
    void aSourceWithUnreadableSecretsDoesNotStartAndReportsReasonWhileOthersRun() {
        adapterBlocksUntilStopped();
        LogSource broken = enabledSource(11L);
        broken.setSecretUnreadable(true);
        LogSource healthy = enabledSource(12L);
        when(repository.findByEnabledTrue()).thenReturn(List.of(broken, healthy));

        orchestrator.reconcile();

        verify(mockAdapter, timeout(1000)).startStreaming(eq(healthy), any());
        verify(mockAdapter, after(150).never()).startStreaming(eq(broken), any());
        assertThat(orchestrator.isStreaming(11L)).isFalse();
        assertThat(orchestrator.isStreaming(12L)).isTrue();
        verify(leases, never()).tryAcquire(11L);
        verify(health, times(1)).error(broken, CollectorOrchestrator.SECRET_UNREADABLE_MESSAGE);
        assertThat(CollectorOrchestrator.SECRET_UNREADABLE_MESSAGE).startsWith("SECRET_UNREADABLE:");

        // Already recorded on the row: next reconcile does not spam the database.
        broken.setStatus(SourceHealthReporter.ERROR);
        broken.setLastError(CollectorOrchestrator.SECRET_UNREADABLE_MESSAGE);
        orchestrator.reconcile();
        verify(health, times(1)).error(broken, CollectorOrchestrator.SECRET_UNREADABLE_MESSAGE);

        // Direct startSource is also refused without acquiring a lease.
        orchestrator.startSource(broken);
        verify(leases, never()).takeOver(11L);
        orchestrator.shutdown();
    }
}
