package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.faultlens.collector.adapter.ConnectionTestResult;
import com.faultlens.collector.adapter.SourceSink;
import com.faultlens.collector.adapter.SshAdapter;
import com.faultlens.collector.adapter.SshTargetPolicy;
import com.faultlens.collector.config.CollectorProperties;
import com.faultlens.collector.model.LogSource;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.enums.LogSourceType;
import com.faultlens.common.exception.CollectorException;
import com.faultlens.common.tenant.HostSourcePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;

/**
 * End-to-end integration test against a real OpenSSH server container covering:
 * <ul>
 *   <li>host key probing without authentication (matching {@code ssh-keygen -lf}),</li>
 *   <li>host key mismatch rejection ({@code HOST_KEY_MISMATCH}),</li>
 *   <li>OpenSSH ed25519 private key authentication (plain and passphrase-protected),</li>
 *   <li>live log streaming in {@code mode=file}.</li>
 * </ul>
 */
@Testcontainers
class SshAdapterIT {
    private static final long WORKSPACE = 4L;
    private static final String SSH_USER = "logreader";
    private static final String KEY_PASSPHRASE = "test-passphrase-42";
    private static final String LOG_FILE = "/var/log/testapp.log";
    private static final ObjectMapper JSON = new ObjectMapper();

    @Container
    static final GenericContainer<?> SSHD = new GenericContainer<>(
            new ImageFromDockerfile("faultlens-test-sshd", false)
                    .withDockerfileFromBuilder(builder -> builder
                            .from("alpine:latest")
                            .run("apk add --no-cache openssh-server openssh-keygen coreutils")
                            .run("ssh-keygen -t ed25519 -f /etc/ssh/ssh_host_ed25519_key -N ''")
                            .run("adduser -D -s /bin/sh " + SSH_USER
                                    + " && passwd -u " + SSH_USER
                                    + " && mkdir -p /home/" + SSH_USER + "/.ssh"
                                    + " && ssh-keygen -t ed25519 -f /tmp/client_plain -N ''"
                                    + " && ssh-keygen -t ed25519 -f /tmp/client_enc -N '" + KEY_PASSPHRASE + "'"
                                    + " && cat /tmp/client_plain.pub /tmp/client_enc.pub > /home/" + SSH_USER + "/.ssh/authorized_keys"
                                    + " && chown -R " + SSH_USER + ":" + SSH_USER + " /home/" + SSH_USER + "/.ssh"
                                    + " && chmod 700 /home/" + SSH_USER + "/.ssh"
                                    + " && chmod 600 /home/" + SSH_USER + "/.ssh/authorized_keys"
                                    + " && touch " + LOG_FILE
                                    + " && chmod 644 " + LOG_FILE)
                            .run("printf '%s\\n' "
                                    + "'HostKey /etc/ssh/ssh_host_ed25519_key' "
                                    + "'PubkeyAuthentication yes' "
                                    + "'PasswordAuthentication no' "
                                    + "'PermitRootLogin no' "
                                    + "> /etc/ssh/sshd_config")
                            .expose(22)
                            .cmd("/usr/sbin/sshd", "-D", "-e")
                            .build()))
            .withExposedPorts(22)
            .waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofSeconds(30)));

    private static String serverFingerprint;
    private static String plainPrivateKey;
    private static String encryptedPrivateKey;

    private SshAdapter adapter;
    private Thread streamer;

    @BeforeAll
    static void loadKeysFromContainer() throws Exception {
        var fpExec = SSHD.execInContainer("ssh-keygen", "-lf", "/etc/ssh/ssh_host_ed25519_key.pub");
        assertThat(fpExec.getExitCode()).isZero();
        // Format: "256 SHA256:<base64> root@host (ED25519)"
        serverFingerprint = fpExec.getStdout().trim().split("\\s+")[1];
        assertThat(serverFingerprint).startsWith("SHA256:");

        plainPrivateKey = SSHD.execInContainer("cat", "/tmp/client_plain").getStdout();
        encryptedPrivateKey = SSHD.execInContainer("cat", "/tmp/client_enc").getStdout();
        assertThat(plainPrivateKey).contains("BEGIN OPENSSH PRIVATE KEY");
        assertThat(encryptedPrivateKey).contains("BEGIN OPENSSH PRIVATE KEY");
    }

    @BeforeEach
    void setUp() {
        CollectorProperties props = new CollectorProperties();
        props.getSsh().setConnectTimeoutMs(5000);
        props.getSsh().setRetryIntervalSeconds(1);
        props.getSsh().setAllowPrivateTargets(true);
        HostSourcePermissions permissions = mock(HostSourcePermissions.class);
        when(permissions.allowed(WORKSPACE)).thenReturn(true); // the container is a private target
        adapter = new SshAdapter(props, new SshTargetPolicy(props, permissions));
    }

    @AfterEach
    void tearDown() throws Exception {
        adapter.stopStreaming("101");
        if (streamer != null) {
            streamer.join(TimeUnit.SECONDS.toMillis(5));
        }
    }

    @Test
    void probesFingerprintMatchingSshKeygenWithoutAuthenticating() throws Exception {
        // Use a syntactically valid dummy PEM key that is NOT authorized on the server:
        // probing must still succeed in returning the fingerprint without ever attempting auth.
        String unauthKey = "-----BEGIN OPENSSH PRIVATE KEY-----\nINVALID\n-----END OPENSSH PRIVATE KEY-----\n";
        LogSource source = sshSource(Map.of(
                "host", SSHD.getHost(),
                "port", String.valueOf(SSHD.getMappedPort(22)),
                "username", SSH_USER,
                "privateKey", unauthKey,
                "mode", "file",
                "logFilePath", LOG_FILE));

        ConnectionTestResult result = adapter.testConnectionDetailed(source);

        assertThat(result.connected()).isFalse();
        assertThat(result.errorCode()).isEqualTo(SshAdapter.CODE_HOST_KEY_UNVERIFIED);
        assertThat(result.hostKeyFingerprint()).isEqualTo(serverFingerprint);
        assertThat(result.hostKeyType()).isEqualTo("ssh-ed25519");
    }

    @Test
    void rejectsMismatchedFingerprintBeforeAuthAndReturnsActualServerKey() throws Exception {
        String wrongFp = "SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
        LogSource source = sshSource(Map.of(
                "host", SSHD.getHost(),
                "port", String.valueOf(SSHD.getMappedPort(22)),
                "username", SSH_USER,
                "privateKey", plainPrivateKey,
                "hostKeyFingerprint", wrongFp,
                "mode", "file",
                "logFilePath", LOG_FILE));

        ConnectionTestResult result = adapter.testConnectionDetailed(source);

        assertThat(result.connected()).isFalse();
        assertThat(result.errorCode()).isEqualTo(SshAdapter.CODE_HOST_KEY_MISMATCH);
        assertThat(result.hostKeyFingerprint()).isEqualTo(serverFingerprint);
        assertThat(result.hostKeyType()).isEqualTo("ssh-ed25519");
    }

    @Test
    void authenticatesWithEd25519PrivateKeyPlainAndPassphraseProtected() throws Exception {
        LogSource plainSource = sshSource(Map.of(
                "host", SSHD.getHost(),
                "port", String.valueOf(SSHD.getMappedPort(22)),
                "username", SSH_USER,
                "privateKey", plainPrivateKey,
                "hostKeyFingerprint", serverFingerprint,
                "mode", "file",
                "logFilePath", LOG_FILE));
        ConnectionTestResult plainResult = adapter.testConnectionDetailed(plainSource);
        assertThat(plainResult.connected()).isTrue();
        assertThat(plainResult.hostKeyFingerprint()).isEqualTo(serverFingerprint);
        assertThat(plainResult.hostKeyType()).isEqualTo("ssh-ed25519");

        LogSource encryptedSource = sshSource(Map.of(
                "host", SSHD.getHost(),
                "port", String.valueOf(SSHD.getMappedPort(22)),
                "username", SSH_USER,
                "privateKey", encryptedPrivateKey,
                "passphrase", KEY_PASSPHRASE,
                "hostKeyFingerprint", serverFingerprint,
                "mode", "file",
                "logFilePath", LOG_FILE));
        assertThat(adapter.testConnectionDetailed(encryptedSource).connected()).isTrue();

        LogSource wrongPassphrase = sshSource(Map.of(
                "host", SSHD.getHost(),
                "port", String.valueOf(SSHD.getMappedPort(22)),
                "username", SSH_USER,
                "privateKey", encryptedPrivateKey,
                "passphrase", "wrong-pass",
                "hostKeyFingerprint", serverFingerprint,
                "mode", "file",
                "logFilePath", LOG_FILE));
        ConnectionTestResult badPass = adapter.testConnectionDetailed(wrongPassphrase);
        assertThat(badPass.connected()).isFalse();
        assertThat(badPass.errorCode()).isEqualTo(SshAdapter.CODE_SSH_INVALID_KEY);
    }

    @Test
    void streamsAppendedLinesInFileModeOverVerifiedSshKeyConnection() throws Exception {
        LogSource source = sshSource(Map.of(
                "host", SSHD.getHost(),
                "port", String.valueOf(SSHD.getMappedPort(22)),
                "username", SSH_USER,
                "privateKey", plainPrivateKey,
                "hostKeyFingerprint", serverFingerprint,
                "mode", "file",
                "logFilePath", LOG_FILE));

        List<LogEventDto> events = new CopyOnWriteArrayList<>();
        streamer = new Thread(() -> adapter.startStreaming(source, events::add), "ssh-it-stream");
        streamer.setDaemon(true);
        streamer.start();

        // Wait briefly for tail -F -n 0 to attach, then append lines.
        Thread.sleep(1000);
        SSHD.execInContainer("sh", "-c",
                "printf '2026-12-15 INFO first-ssh-line\\n2026-12-15 ERROR second-ssh-line\\n' >> " + LOG_FILE);

        await().atMost(Duration.ofSeconds(10)).until(() -> events.size() >= 2);
        assertThat(events)
                .extracting(LogEventDto::getMessage)
                .contains("2026-12-15 INFO first-ssh-line", "2026-12-15 ERROR second-ssh-line");
        assertThat(events.getFirst().getSource()).isEqualTo("ssh");
        assertThat(events.getFirst().getCluster()).isEqualTo(SSHD.getHost());
    }

    @Test
    void rejectsLocalhostContainerWhenAllowPrivateTargetsIsFalse() throws Exception {
        CollectorProperties strictProps = new CollectorProperties();
        SshAdapter strictAdapter = new SshAdapter(strictProps, new SshTargetPolicy(strictProps, mock(HostSourcePermissions.class)));
        LogSource source = sshSource(Map.of(
                "host", SSHD.getHost(),
                "port", String.valueOf(SSHD.getMappedPort(22)),
                "username", SSH_USER,
                "privateKey", plainPrivateKey,
                "hostKeyFingerprint", serverFingerprint,
                "mode", "file",
                "logFilePath", LOG_FILE));

        assertThatThrownBy(() -> strictAdapter.testConnectionDetailed(source))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);
    }

    @Test
    void streamingHaltsOnHostKeyMismatchWithoutRetryingAndUsesGenericHealthMessage() throws Exception {
        String wrongFp = "SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
        LogSource source = sshSource(Map.of(
                "host", SSHD.getHost(),
                "port", String.valueOf(SSHD.getMappedPort(22)),
                "username", SSH_USER,
                "privateKey", plainPrivateKey,
                "hostKeyFingerprint", wrongFp,
                "mode", "file",
                "logFilePath", LOG_FILE));

        List<String> errors = new CopyOnWriteArrayList<>();
        adapter.startStreaming(source, new SourceSink() {
            @Override
            public void accept(LogEventDto event) {}

            @Override
            public void error(String message) {
                errors.add(message);
            }
        });

        assertThat(errors).containsExactly(
                SshAdapter.CODE_HOST_KEY_MISMATCH
                        + ": server host key does not match the confirmed fingerprint");
    }

    private static LogSource sshSource(Map<String, String> config) throws Exception {
        return LogSource.builder()
                .id(101L)
                .workspaceId(WORKSPACE)
                .name("ssh-it-box")
                .type(LogSourceType.SSH)
                .config(JSON.writeValueAsString(config))
                .enabled(true)
                .build();
    }
}
