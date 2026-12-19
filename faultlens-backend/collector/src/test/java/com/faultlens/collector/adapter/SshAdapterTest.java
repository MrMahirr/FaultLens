package com.faultlens.collector.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.faultlens.collector.config.CollectorProperties;
import com.faultlens.collector.model.LogSource;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.enums.LogSourceType;
import com.faultlens.common.exception.CollectorException;
import java.io.IOException;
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
        adapter = new SshAdapter(properties, new SshTargetPolicy(properties));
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
        SshAdapter recordingAdapter = new SshAdapter(properties, new SshTargetPolicy(properties), sleeps::add);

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

            SshAdapter failingAdapter = new SshAdapter(properties, new SshTargetPolicy(properties), sleeps::add) {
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
        SshAdapter blocking = new SshAdapter(properties, new SshTargetPolicy(properties)) {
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

        SshAdapter flakyAdapter = new SshAdapter(properties, new SshTargetPolicy(properties), sleeps::add) {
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
