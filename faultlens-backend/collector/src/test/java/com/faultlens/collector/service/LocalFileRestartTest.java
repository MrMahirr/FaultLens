package com.faultlens.collector.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.faultlens.collector.adapter.LocalFileAdapter;
import com.faultlens.collector.adapter.LocalFilePathPolicy;
import com.faultlens.collector.config.CollectorProperties;
import com.faultlens.collector.kafka.LogEventProducer;
import com.faultlens.collector.model.LogSource;
import com.faultlens.collector.repository.LogSourceRepository;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.enums.LogSourceType;
import com.faultlens.common.tenant.DailyLineQuota;
import com.faultlens.common.tenant.HostSourcePermissions;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Edits, stops and starts of a LOCAL_FILE source through the real orchestrator and the real adapter:
 * which lines of the file arrive, and how often.
 */
class LocalFileRestartTest {
    /** More than two polls: a second reader, or a replay, would have shown by then. */
    private static final Duration QUIET = Duration.ofMillis(2500);

    @TempDir
    Path dir;

    private final List<String> delivered = new CopyOnWriteArrayList<>();
    private final CountDownLatch busy = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final CountDownLatch firstTaskHeld = new CountDownLatch(1);
    private final AtomicReference<Thread> held = new AtomicReference<>();
    private volatile boolean holdFirstTask;
    private CollectorOrchestrator orchestrator;
    private Path file;

    @BeforeEach
    void setUp() throws Exception {
        LogEventProducer producer = mock(LogEventProducer.class);
        when(producer.send(any())).thenAnswer(call -> {
            String message = call.<LogEventDto>getArgument(0).getMessage();
            if (message.equals("slow")) {
                busy.countDown();
                awaitUninterruptibly(release);
            }
            delivered.add(message);
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        });
        SourceLeaseManager leases = mock(SourceLeaseManager.class);
        when(leases.tryAcquire(anyLong())).thenReturn(true);
        HostSourcePermissions permissions = mock(HostSourcePermissions.class);
        when(permissions.allowed(any())).thenReturn(true);
        CollectorProperties properties = new CollectorProperties();
        properties.getFile().setAllowedDirs(List.of(dir.toString()));
        LocalFilePathPolicy policy = new LocalFilePathPolicy(properties) {
            @Override
            public boolean isAllowed(String rawPath) {
                // Called by the task before it registers its run.
                if (holdFirstTask && held.compareAndSet(null, Thread.currentThread())) {
                    firstTaskHeld.countDown();
                    awaitUninterruptibly(release);
                }
                return super.isAllowed(rawPath);
            }
        };
        orchestrator = new CollectorOrchestrator(mock(LogSourceRepository.class), producer,
                List.of(new LocalFileAdapter(policy)), leases, mock(SourceHealthReporter.class), permissions,
                new LineUsageRecorder(mock(DailyLineQuota.class)));
        file = Files.writeString(dir.resolve("app.log"), "history\n");
    }

    @AfterEach
    void tearDown() {
        release.countDown();
        orchestrator.shutdown();
    }

    @Test
    void anEditNeitherLosesNorRepeatsALine() throws Exception {
        startAndAwaitReading(file);

        append("before the edit"); // the reader sleeps after its last poll
        orchestrator.restartSource(source(file));
        append("after the edit");

        assertDelivered("ready", "before the edit", "after the edit");
    }

    /** The old reader is in the middle of a backlog and still busy with a line when the new one starts. */
    @Test
    void anEditDuringABacklogGoesOnAfterTheLineInProgress() throws Exception {
        startAndAwaitReading(file);
        append("slow", "second", "third", "fourth");
        awaitUninterruptibly(busy);

        orchestrator.restartSource(source(file));
        orchestrator.restartSource(source(file)); // replaces a run that still waits for the first one
        append("after the edit");
        assertThat(delivered).containsExactly("ready");
        release.countDown();

        assertDelivered("ready", "slow", "second", "third", "fourth", "after the edit");
    }

    @Test
    void aFileThatWasTruncatedBeforeTheEditIsReadFromTheTop() throws Exception {
        startAndAwaitReading(file);

        Files.writeString(file, "new\n", StandardOpenOption.TRUNCATE_EXISTING);
        orchestrator.restartSource(source(file));

        assertDelivered("ready", "new");
    }

    @Test
    void whatIsWrittenWhileASourceIsDisabledIsNotReplayed() throws Exception {
        startAndAwaitReading(file);

        orchestrator.stopSource(source(file));
        append("while disabled");
        orchestrator.startSource(source(file));
        awaitReading(file, "enabled again");

        assertDelivered("ready", "enabled again");
    }

    /** The edit that disables a source ends it like a stop does. */
    @Test
    void anEditThatDisablesTheSourceKeepsNoPosition() throws Exception {
        startAndAwaitReading(file);
        LogSource disabled = source(file);
        disabled.setEnabled(false);

        orchestrator.restartSource(disabled);
        append("while disabled");
        orchestrator.restartSource(source(file));
        awaitReading(file, "enabled again");

        assertDelivered("ready", "enabled again");
    }

    @Test
    void aPositionIsNotCarriedToAnotherFileNorBack() throws Exception {
        startAndAwaitReading(file);
        Path other = Files.writeString(dir.resolve("other.log"), "a longer history of another file\nand more\n");

        orchestrator.restartSource(source(other));
        append("not configured now");
        awaitReading(other, "other");
        orchestrator.restartSource(source(file));
        awaitReading(file, "back");

        assertDelivered("ready", "other", "back");
    }

    /** Start, stop, start: the first task registers its run only when the second one already reads. */
    @Test
    void aFirstTaskThatIsLateDoesNotStopTheSecond() throws Exception {
        holdFirstTask = true;
        orchestrator.startSource(source(file));
        awaitUninterruptibly(firstTaskHeld);
        orchestrator.stopSource(source(file));
        startAndAwaitReading(file);

        release.countDown();
        // Back in the thread pool, waiting for work: the first task is over.
        await().atMost(Duration.ofSeconds(10)).until(() -> held.get().getState() == Thread.State.TIMED_WAITING);
        append("still collected");

        assertDelivered("ready", "still collected");
        assertThat(orchestrator.isStreaming(1L)).isTrue();
    }

    private void startAndAwaitReading(Path path) throws Exception {
        orchestrator.startSource(source(path));
        awaitReading(path, "ready");
    }

    /**
     * Returns when the reader has delivered the line, written once it has its start position (the end of
     * the file), and so sleeps for a second.
     */
    private void awaitReading(Path path, String line) throws Exception {
        Thread.sleep(400);
        Files.writeString(path, line + "\n", StandardOpenOption.APPEND);
        awaitDelivered(line);
    }

    private void awaitDelivered(String line) {
        await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(50)).until(() -> {
            orchestrator.flushIdleEvents();
            return delivered.contains(line);
        });
    }

    private void assertDelivered(String... lines) throws Exception {
        awaitDelivered(lines[lines.length - 1]);
        Thread.sleep(QUIET.toMillis());
        orchestrator.flushIdleEvents();
        assertThat(delivered).containsExactly(lines);
    }

    private void append(String... lines) throws Exception {
        Files.writeString(file, String.join("\n", lines) + "\n", StandardOpenOption.APPEND);
    }

    /** As stuck as a blocked read or send: an interrupt does not end the wait, but stays set. */
    private static void awaitUninterruptibly(CountDownLatch latch) {
        boolean interrupted = false;
        while (true) {
            try {
                latch.await();
                break;
            } catch (InterruptedException ex) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static LogSource source(Path path) {
        return LogSource.builder().id(1L).workspaceId(4L).projectId(6L).name("app-file").enabled(true)
                .type(LogSourceType.LOCAL_FILE).config("{\"logFilePath\":\"" + path + "\"}").build();
    }
}
