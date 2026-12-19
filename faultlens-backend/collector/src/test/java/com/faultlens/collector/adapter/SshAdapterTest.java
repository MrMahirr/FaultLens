package com.faultlens.collector.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;

import com.faultlens.collector.config.CollectorProperties;
import com.faultlens.collector.model.LogSource;
import com.faultlens.collector.support.PermittedWorkspaces;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.enums.LogSourceType;
import com.faultlens.common.exception.CollectorException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SshAdapterTest {
    private static final String FP = "SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU";

    private CollectorProperties properties;
    private SshAdapter adapter;

    @BeforeEach
    void setUp() {
        properties = new CollectorProperties();
        adapter = new SshAdapter(properties, new SshTargetPolicy(properties, PermittedWorkspaces.none()));
    }

    @Test
    void legacyPasswordSourceWithoutHostKeyFingerprintReportsErrorAndDoesNotConnect() {
        LogSource source = LogSource.builder()
                .id(10L)
                .name("legacy-ssh")
                .type(LogSourceType.SSH)
                .config("{\"host\":\"127.0.0.1\",\"port\":\"1\",\"username\":\"ops\","
                        + "\"password\":\"pw\",\"logFilePath\":\"/var/log/app.log\"}")
                .build();

        List<String> errors = new ArrayList<>();
        List<LogEventDto> events = new ArrayList<>();
        adapter.startStreaming(source, new SourceSink() {
            @Override
            public void accept(LogEventDto event) {
                events.add(event);
            }

            @Override
            public void error(String message) {
                errors.add(message);
            }
        });

        assertThat(events).isEmpty();
        assertThat(errors).containsExactly(SshSourceConfig.HOST_KEY_NOT_CONFIRMED_REASON);
    }

    @Test
    void legacySourceWithUnsafeLogFilePathReportsErrorWithoutSilentFallback() {
        LogSource source = LogSource.builder()
                .id(11L)
                .name("bad-path-ssh")
                .type(LogSourceType.SSH)
                .config("{\"host\":\"127.0.0.1\",\"username\":\"ops\",\"password\":\"pw\","
                        + "\"hostKeyFingerprint\":\"" + FP + "\","
                        + "\"logFilePath\":\"/var/log/app.log; id\"}")
                .build();

        List<String> errors = new ArrayList<>();
        adapter.startStreaming(source, new SourceSink() {
            @Override
            public void accept(LogEventDto event) {}

            @Override
            public void error(String message) {
                errors.add(message);
            }
        });

        assertThat(errors).hasSize(1);
        assertThat(errors.getFirst()).contains("Invalid SSH logFilePath");
    }

    @Test
    void rejectsLegacyPrivateKeyPathAtStreamingTime() {
        LogSource source = LogSource.builder()
                .id(12L)
                .name("key-path-ssh")
                .type(LogSourceType.SSH)
                .config("{\"host\":\"127.0.0.1\",\"username\":\"ops\",\"privateKeyPath\":\"/etc/passwd\","
                        + "\"hostKeyFingerprint\":\"" + FP + "\","
                        + "\"logFilePath\":\"/var/log/app.log\"}")
                .build();

        List<String> errors = new ArrayList<>();
        adapter.startStreaming(source, new SourceSink() {
            @Override
            public void accept(LogEventDto event) {}

            @Override
            public void error(String message) {
                errors.add(message);
            }
        });

        assertThat(errors).hasSize(1);
        assertThat(errors.getFirst()).contains("privateKeyPath");
    }

    @Test
    void rejectsPrivateTargetOnTestAndHaltsStreamingWithoutRetrying() {
        LogSource source = LogSource.builder()
                .id(13L)
                .name("ssrf-ssh")
                .type(LogSourceType.SSH)
                .config("{\"host\":\"169.254.169.254\",\"username\":\"ops\",\"password\":\"pw\","
                        + "\"hostKeyFingerprint\":\"" + FP + "\",\"logFilePath\":\"/var/log/app.log\"}")
                .build();

        assertThatThrownBy(() -> adapter.testConnectionDetailed(source))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);

        List<Long> sleeps = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        SshAdapter recordingAdapter = new SshAdapter(properties, new SshTargetPolicy(properties, PermittedWorkspaces.none()), sleeps::add);

        recordingAdapter.startStreaming(source, new SourceSink() {
            @Override
            public void accept(LogEventDto event) {}

            @Override
            public void error(String message) {
                errors.add(message);
            }
        });

        assertThat(sleeps).isEmpty();
        assertThat(errors).containsExactly(
                SshAdapter.genericHealthMessage(SshTargetPolicy.CODE_TARGET_NOT_ALLOWED));
    }

    /**
     * A name server that is down for a moment must not halt the source until somebody edits it. A name
     * that now leads to an internal address does. A test of the source answers the same to both.
     */
    @Test
    void anUnresolvableHostIsRetriedWhileStreamingButADisallowedAddressIsNot() {
        properties.getSsh().setRetryIntervalSeconds(5);
        properties.getSsh().setMaxRetryIntervalSeconds(10);
        AtomicInteger lookups = new AtomicInteger();
        SshTargetPolicy policy = new SshTargetPolicy(properties, PermittedWorkspaces.none(), host ->
                switch (lookups.incrementAndGet()) {
                    case 1, 2, 5 -> throw new UnknownHostException(host);
                    case 3 -> new InetAddress[0];
                    default -> new InetAddress[] {InetAddress.getByName("10.0.0.5")};
                });
        List<Long> sleeps = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        SshAdapter streaming = new SshAdapter(properties, policy, sleeps::add);
        LogSource source = LogSource.builder().id(17L).workspaceId(4L).name("ssh").type(LogSourceType.SSH)
                .config("{\"host\":\"logs.example.com\",\"username\":\"ops\",\"password\":\"pw\","
                        + "\"hostKeyFingerprint\":\"" + FP + "\",\"logFilePath\":\"/var/log/app.log\"}")
                .build();

        streaming.startStreaming(source, new SourceSink() {
            @Override
            public void accept(LogEventDto event) {}

            @Override
            public void error(String message) {
                errors.add(message);
            }
        });

        String retried = SshAdapter.genericHealthMessage(SshAdapter.CODE_SSH_CONNECTION_FAILED);
        String halted = SshAdapter.genericHealthMessage(SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);
        assertThat(errors).containsExactly(retried, retried, retried, halted);
        assertThat(sleeps).as("the normal backoff, none after the halt").containsExactly(5L, 10L, 10L);
        assertThat(SshAdapter.isNonRetryableError(retried)).isFalse();
        assertThat(SshAdapter.isNonRetryableError(halted)).isTrue();
        Throwable unresolved = catchThrowable(() -> streaming.testConnectionDetailed(source));
        Throwable disallowed = catchThrowable(() -> streaming.testConnectionDetailed(source));
        assertThat(lookups).hasValue(6);
        assertThat(unresolved).hasMessage(disallowed.getMessage())
                .hasFieldOrPropertyWithValue("errorCode", SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);
        assertThat(disallowed).hasFieldOrPropertyWithValue("errorCode", SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);
    }

    /** The permission is the one of the source's own workspace, when testing and when collecting. */
    @Test
    void asksForTheWorkspaceOfTheSource() {
        properties.getSsh().setAllowPrivateTargets(true);
        LogSource source = LogSource.builder()
                .id(16L).workspaceId(4L)
                .name("internal-ssh")
                .type(LogSourceType.SSH)
                .config("{\"host\":\"127.0.0.1\",\"port\":\"1\",\"username\":\"ops\",\"password\":\"pw\","
                        + "\"hostKeyFingerprint\":\"" + FP + "\",\"logFilePath\":\"/var/log/app.log\"}")
                .build();

        SshAdapter permitted = new SshAdapter(properties, new SshTargetPolicy(properties, PermittedWorkspaces.of(4L)));
        assertThat(permitted.testConnectionDetailed(source).errorCode()).as("allowed, but nobody listens on port 1")
                .isEqualTo(SshAdapter.CODE_SSH_CONNECTION_FAILED);

        SshAdapter foreign = new SshAdapter(properties, new SshTargetPolicy(properties, PermittedWorkspaces.of(5L)));
        assertThatThrownBy(() -> foreign.testConnectionDetailed(source))
                .hasFieldOrPropertyWithValue("errorCode", SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);
        List<String> errors = new ArrayList<>();
        foreign.startStreaming(source, new SourceSink() {
            @Override
            public void accept(LogEventDto event) {}

            @Override
            public void error(String message) {
                errors.add(message);
            }
        });
        assertThat(errors).containsExactly(SshAdapter.genericHealthMessage(SshTargetPolicy.CODE_TARGET_NOT_ALLOWED));
    }

    /** What the collector asks when a workspace loses the permission. */
    @Test
    void saysWhetherARunningSourceIsConnectedWithoutACheckOfItsTarget() throws Exception {
        assertThat(uncheckedWhileConnecting(true, PermittedWorkspaces.of(4L))).isTrue();
        assertThat(uncheckedWhileConnecting(true, PermittedWorkspaces.none())).as("checked").isFalse();
        assertThat(uncheckedWhileConnecting(false, PermittedWorkspaces.of(4L))).as("flag off: checked").isFalse();
    }

    /** Streams from a server that accepts the connection and then says nothing. */
    private boolean uncheckedWhileConnecting(boolean privateTargets, PermittedWorkspaces workspaces) throws Exception {
        try (ServerSocket silent = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            properties.getSsh().setAllowPrivateTargets(privateTargets);
            CountDownLatch resolved = new CountDownLatch(1);
            SshAdapter streaming = new SshAdapter(properties, new SshTargetPolicy(properties, workspaces) {
                @Override
                public InetAddress resolveAndRequireAllowed(String host, Long workspaceId) {
                    try {
                        boolean mayBePrivate = properties.getSsh().isAllowPrivateTargets()
                                && workspaces.allowed(workspaceId);
                        return mayBePrivate ? super.resolveAndRequireAllowed(host, workspaceId)
                                : InetAddress.getLoopbackAddress(); // stands for a checked public address
                    } finally {
                        resolved.countDown();
                    }
                }
            });
            LogSource source = LogSource.builder().id(18L).workspaceId(4L).name("ssh").type(LogSourceType.SSH)
                    .config("{\"host\":\"127.0.0.1\",\"port\":\"" + silent.getLocalPort() + "\",\"username\":\"ops\","
                            + "\"password\":\"pw\",\"hostKeyFingerprint\":\"" + FP + "\","
                            + "\"logFilePath\":\"/var/log/app.log\"}")
                    .build();
            assertThat(streaming.mayReachInternalNetwork("18")).as("not running").isFalse();
            Thread stream = Thread.ofPlatform().daemon().start(() -> streaming.startStreaming(source, event -> { }));
            boolean unchecked;
            try (Socket connection = silent.accept()) {
                assertThat(resolved.await(5, TimeUnit.SECONDS)).isTrue();
                unchecked = streaming.mayReachInternalNetwork("18");
                assertThat(streaming.mayReachInternalNetwork("19")).as("another source").isFalse();
                streaming.stopStreaming("18");
                stream.interrupt();
            }
            stream.join(TimeUnit.SECONDS.toMillis(10));
            assertThat(stream.isAlive()).isFalse();
            assertThat(streaming.mayReachInternalNetwork("18")).as("ended").isFalse();
            return unchecked;
        }
    }

    @Test
    void haltsImmediatelyWithoutRetryOnHostKeyMismatchAndAuthFailed() {
        LogSource source = LogSource.builder()
                .id(14L)
                .name("ssh-box")
                .type(LogSourceType.SSH)
                .config("{\"host\":\"93.184.216.34\",\"username\":\"ops\",\"password\":\"pw\","
                        + "\"hostKeyFingerprint\":\"" + FP + "\",\"logFilePath\":\"/var/log/app.log\"}")
                .build();

        for (String terminalCode : List.of(SshAdapter.CODE_HOST_KEY_MISMATCH, SshAdapter.CODE_SSH_AUTH_FAILED)) {
            List<Long> sleeps = new ArrayList<>();
            List<String> errors = new ArrayList<>();
            AtomicInteger attempts = new AtomicInteger();

            SshAdapter failingAdapter = new SshAdapter(properties, new SshTargetPolicy(properties, PermittedWorkspaces.none()), sleeps::add) {
                @Override
                void streamOnce(StreamRuns.Run run, LogSource src, SshSourceConfig cfg, SourceSink onEvent, Runnable onConnected) {
                    attempts.incrementAndGet();
                    throw new CollectorException("raw sensitive detail", terminalCode);
                }
            };

            failingAdapter.startStreaming(source, new SourceSink() {
                @Override
                public void accept(LogEventDto event) {}

                @Override
                public void error(String message) {
                    errors.add(message);
                }
            });

            assertThat(attempts.get()).isEqualTo(1);
            assertThat(sleeps).isEmpty();
            assertThat(errors).containsExactly(SshAdapter.genericHealthMessage(terminalCode));
            assertThat(errors.getFirst()).doesNotContain("raw sensitive detail");
        }
    }

    /** Regression: the cleanup of an old stream that ends late removed the id of the new one. */
    @Test
    void anOldStreamThatEndsLateDoesNotEndTheNewOne() throws Exception {
        LogSource source = LogSource.builder()
                .id(17L)
                .name("edited-ssh")
                .type(LogSourceType.SSH)
                .config("{\"host\":\"93.184.216.34\",\"username\":\"ops\",\"password\":\"pw\","
                        + "\"hostKeyFingerprint\":\"" + FP + "\",\"logFilePath\":\"/var/log/app.log\"}")
                .build();
        List<StreamRuns.Run> started = new CopyOnWriteArrayList<>();
        List<CountDownLatch> ends = List.of(new CountDownLatch(1), new CountDownLatch(1));
        SshAdapter blocking = new SshAdapter(properties, new SshTargetPolicy(properties, PermittedWorkspaces.none())) {
            @Override
            void streamOnce(StreamRuns.Run run, LogSource src, SshSourceConfig cfg, SourceSink onEvent,
                            Runnable onConnected) throws Exception {
                started.add(run);
                ends.get(started.size() - 1).await();
            }
        };
        Thread old = Thread.ofPlatform().daemon().start(() -> blocking.startStreaming(source, event -> { }));
        await().atMost(Duration.ofSeconds(5)).until(() -> started.size() == 1);
        blocking.stopStreaming("17");
        Thread next = Thread.ofPlatform().daemon().start(() -> blocking.startStreaming(source, event -> { }));
        await().atMost(Duration.ofSeconds(5)).until(() -> started.size() == 2);

        ends.getFirst().countDown();
        old.join(TimeUnit.SECONDS.toMillis(5));

        assertThat(old.isAlive()).as("the old stream does not connect again").isFalse();
        assertThat(started).hasSize(2);
        assertThat(started.get(1).isActive()).isTrue();
        blocking.stopStreaming("17");
        ends.getLast().countDown();
        next.join(TimeUnit.SECONDS.toMillis(5));
        assertThat(next.isAlive()).as("a stop still finds the new stream").isFalse();
    }

    @Test
    void usesCappedExponentialBackoffAndGenericHealthErrorsForConnectionFailures() {
        LogSource source = LogSource.builder()
                .id(15L)
                .name("flaky-ssh")
                .type(LogSourceType.SSH)
                .config("{\"host\":\"93.184.216.34\",\"username\":\"ops\",\"password\":\"pw\","
                        + "\"hostKeyFingerprint\":\"" + FP + "\",\"logFilePath\":\"/var/log/app.log\"}")
                .build();

        List<Long> sleeps = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        AtomicInteger attempts = new AtomicInteger();

        SshAdapter flakyAdapter = new SshAdapter(properties, new SshTargetPolicy(properties, PermittedWorkspaces.none()), sleeps::add) {
            @Override
            void streamOnce(StreamRuns.Run run, LogSource src, SshSourceConfig cfg, SourceSink onEvent, Runnable onConnected)
                    throws Exception {
                int attempt = attempts.incrementAndGet();
                if (attempt >= 8) {
                    stopStreaming(String.valueOf(src.getId()));
                    return;
                }
                throw new IOException("internal-socket-error-10.99.0.1");
            }
        };

        flakyAdapter.startStreaming(source, new SourceSink() {
            @Override
            public void accept(LogEventDto event) {}

            @Override
            public void error(String message) {
                errors.add(message);
            }
        });

        assertThat(sleeps).containsExactly(10L, 20L, 40L, 80L, 160L, 300L, 300L);
        assertThat(errors)
                .hasSize(7)
                .allSatisfy(msg -> {
                    assertThat(msg).isEqualTo(SshAdapter.genericHealthMessage(SshAdapter.CODE_SSH_CONNECTION_FAILED));
                    assertThat(msg).doesNotContain("internal-socket-error");
                });
    }
}
