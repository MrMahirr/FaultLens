package com.faultlens.collector.adapter;

import com.faultlens.collector.config.CollectorProperties;
import com.faultlens.collector.mapper.SourceConfigSecrets;
import com.faultlens.collector.model.LogSource;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.enums.LogSourceType;
import com.faultlens.common.enums.Severity;
import com.faultlens.common.exception.CollectorException;
import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongConsumer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class SshAdapter implements LogSourceAdapter {
    public static final String CODE_HOST_KEY_MISMATCH = "HOST_KEY_MISMATCH";
    public static final String CODE_HOST_KEY_UNVERIFIED = "HOST_KEY_UNVERIFIED";
    public static final String CODE_SSH_AUTH_FAILED = "SSH_AUTH_FAILED";
    public static final String CODE_SSH_INVALID_KEY = "SSH_INVALID_KEY";
    public static final String CODE_SSH_CONNECTION_FAILED = "SSH_CONNECTION_FAILED";
    public static final String CODE_SSH_STREAM_FAILED = "SSH_STREAM_FAILED";

    private static final int MAX_STDERR_BYTES = 1024;
    private static final Set<String> NON_RETRYABLE_CODES = Set.of(
            CODE_HOST_KEY_MISMATCH,
            CODE_SSH_AUTH_FAILED,
            CODE_SSH_INVALID_KEY,
            SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);

    private final CollectorProperties properties;
    private final SshTargetPolicy targetPolicy;
    private final LongConsumer sleeper;
    private final StreamRuns runs = new StreamRuns();
    /** Runs (with their source id) connected without a check, as the workspace may reach every address. */
    private final Map<StreamRuns.Run, String> uncheckedTargets = new ConcurrentHashMap<>();

    @Autowired
    public SshAdapter(CollectorProperties properties, SshTargetPolicy targetPolicy) {
        this(properties, targetPolicy, SshAdapter::defaultSleepSeconds);
    }

    SshAdapter(CollectorProperties properties, SshTargetPolicy targetPolicy, LongConsumer sleeper) {
        this.properties = properties;
        this.targetPolicy = targetPolicy;
        this.sleeper = sleeper;
    }

    /**
     * Returns SSH source type.
     */
    @Override
    public LogSourceType getType() {
        return LogSourceType.SSH;
    }

    /**
     * Returns true when the given error code or health error message represents a non-retryable
     * failure that must halt automatic retries until the source is updated or re-tested.
     */
    public static boolean isNonRetryableError(String codeOrMessage) {
        if (codeOrMessage == null || codeOrMessage.isBlank()) {
            return false;
        }
        if (SshSourceConfig.HOST_KEY_NOT_CONFIRMED_REASON.equals(codeOrMessage)) {
            return true;
        }
        for (String code : NON_RETRYABLE_CODES) {
            if (codeOrMessage.equals(code) || codeOrMessage.startsWith(code + ":")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Streams remote log lines over SSH using verified host keys and safe commands.
     */
    @Override
    public void startStreaming(LogSource source, SourceSink onEvent) {
        String sourceId = String.valueOf(source.getId());
        if (source.isSecretUnreadable()) {
            log.warn("SSH source {} has unreadable stored credentials", sourceId);
            onEvent.error(SourceConfigSecrets.CODE_SECRET_UNREADABLE
                    + ": stored credentials could not be decrypted; re-enter them or check the encryption key");
            return;
        }
        SshSourceConfig config;
        try {
            config = SshSourceConfig.parseForStreaming(source.getConfig());
        } catch (CollectorException ex) {
            log.warn("SSH source {} has invalid or unverified config ({}): {}",
                    sourceId, ex.getErrorCode(), ex.getMessage());
            onEvent.error(ex.getMessage());
            return;
        }

        long baseDelay = Math.max(1L, properties.getSsh().getRetryIntervalSeconds());
        long maxDelay = Math.max(baseDelay, properties.getSsh().getMaxRetryIntervalSeconds());
        long retryDelay = baseDelay;

        try (StreamRuns.Run run = runs.begin(sourceId)) {
            while (run.isActive() && !Thread.currentThread().isInterrupted()) {
                AtomicBoolean connected = new AtomicBoolean(false);
                try {
                    streamOnce(run, source, config, onEvent, () -> connected.set(true));
                    retryDelay = baseDelay;
                    if (run.isActive() && !Thread.currentThread().isInterrupted()) {
                        sleeper.accept(baseDelay);
                    }
                } catch (CollectorException ex) {
                    if (!run.isActive() || Thread.currentThread().isInterrupted()) {
                        break;
                    }
                    String code = ex.getErrorCode();
                    String healthMessage = genericHealthMessage(code);
                    if (NON_RETRYABLE_CODES.contains(code)) {
                        log.warn("SSH source {} halted with non-retryable error {}: {}",
                                sourceId, code, ex.getMessage());
                        onEvent.error(healthMessage);
                        return;
                    }
                    if (connected.get()) {
                        retryDelay = baseDelay;
                    }
                    log.warn("SSH stream failed for source {} ({}), retrying in {}s: {}",
                            sourceId, code, retryDelay, ex.getMessage());
                    onEvent.error(healthMessage);
                    sleeper.accept(retryDelay);
                    retryDelay = nextBackoff(retryDelay, maxDelay);
                } catch (Exception ex) {
                    if (!run.isActive() || Thread.currentThread().isInterrupted()) {
                        break;
                    }
                    if (connected.get()) {
                        retryDelay = baseDelay;
                    }
                    log.warn("SSH stream interrupted for source {}, retrying in {}s: {}",
                            sourceId, retryDelay, ex.getMessage());
                    onEvent.error(genericHealthMessage(CODE_SSH_CONNECTION_FAILED));
                    sleeper.accept(retryDelay);
                    retryDelay = nextBackoff(retryDelay, maxDelay);
                } finally {
                    uncheckedTargets.remove(run);
                }
            }
        }
    }

    /**
     * Stops SSH streaming.
     */
    @Override
    public void stopStreaming(String sourceId) {
        runs.stop(sourceId);
    }

    @Override
    public boolean mayReachInternalNetwork(String sourceId) {
        return uncheckedTargets.containsValue(sourceId);
    }

    /**
     * Tests SSH connection.
     */
    @Override
    public boolean testConnection(LogSource source) {
        return testConnectionDetailed(source).connected();
    }

    /**
     * Tests SSH connectivity or probes the remote server's host key when none is configured.
     *
     * <p>Invalid configurations (unsafe paths, container IDs, {@code privateKeyPath}, malformed
     * host/port/key) and disallowed private targets ({@code SSH_TARGET_NOT_ALLOWED}) throw
     * {@link CollectorException} (HTTP 400). Probing an unverified host key never sends
     * authentication credentials or executes remote commands.
     */
    @Override
    public ConnectionTestResult testConnectionDetailed(LogSource source) {
        if (source.isSecretUnreadable()) {
            throw new CollectorException(
                    "Stored credentials could not be decrypted; re-enter them",
                    SourceConfigSecrets.CODE_SECRET_UNREADABLE);
        }
        SshSourceConfig config = SshSourceConfig.parseForTest(source.getConfig());
        InetAddress resolved = targetPolicy.resolveAndRequireAllowed(config.host(), source.getWorkspaceId());
        if (!config.hasHostKeyFingerprint()) {
            return probeHostKey(config, resolved);
        }
        return verifyAndAuthenticate(config, resolved);
    }

    private ConnectionTestResult probeHostKey(SshSourceConfig config, InetAddress resolved) {
        SshHostKeyVerifier verifier = SshHostKeyVerifier.probe();
        Session session = null;
        try {
            JSch jsch = new JSch();
            jsch.setHostKeyRepository(verifier);
            String connectHost = resolved != null ? resolved.getHostAddress() : config.host();
            session = jsch.getSession(config.username(), connectHost, config.port());
            session.setHostKeyAlias(config.host());
            session.setConfig("StrictHostKeyChecking", "yes");
            session.setConfig("PreferredAuthentications", "none");
            session.connect(properties.getSsh().getConnectTimeoutMs());
            // Probe verifier always returns NOT_INCLUDED with StrictHostKeyChecking=yes,
            // so connect() must fail before authentication.
            return ConnectionTestResult.failed(
                    CODE_HOST_KEY_UNVERIFIED,
                    "Server host key is not yet confirmed",
                    verifier.observedFingerprint(),
                    verifier.observedKeyType());
        } catch (JSchException ex) {
            if (verifier.observedFingerprint() != null) {
                return ConnectionTestResult.failed(
                        CODE_HOST_KEY_UNVERIFIED,
                        "Server host key is not yet confirmed",
                        verifier.observedFingerprint(),
                        verifier.observedKeyType());
            }
            log.warn("SSH host key probe failed for {}:{}: {}", config.host(), config.port(), ex.getMessage());
            return ConnectionTestResult.failed(
                    CODE_SSH_CONNECTION_FAILED,
                    "Could not connect to SSH server",
                    null,
                    null);
        } finally {
            if (session != null) {
                session.disconnect();
            }
        }
    }

    private ConnectionTestResult verifyAndAuthenticate(SshSourceConfig config, InetAddress resolved) {
        SshHostKeyVerifier verifier = SshHostKeyVerifier.verify(config.hostKeyFingerprint());
        Session session = null;
        try {
            session = openVerifiedSession(config, resolved, verifier);
            boolean connected = session.isConnected();
            if (connected) {
                return ConnectionTestResult.connected(
                        verifier.observedFingerprint(), verifier.observedKeyType());
            }
            return ConnectionTestResult.failed(
                    CODE_SSH_CONNECTION_FAILED,
                    "Could not connect to SSH server",
                    verifier.observedFingerprint(),
                    verifier.observedKeyType());
        } catch (CollectorException ex) {
            return ConnectionTestResult.failed(
                    ex.getErrorCode(),
                    ex.getMessage(),
                    verifier.observedFingerprint(),
                    verifier.observedKeyType());
        } catch (JSchException ex) {
            if (verifier.isMismatch()) {
                return ConnectionTestResult.failed(
                        CODE_HOST_KEY_MISMATCH,
                        "HOST_KEY_MISMATCH: server host key does not match the confirmed fingerprint",
                        verifier.observedFingerprint(),
                        verifier.observedKeyType());
            }
            if (verifier.isMatched() && isAuthFailure(ex)) {
                return ConnectionTestResult.failed(
                        CODE_SSH_AUTH_FAILED,
                        "SSH authentication failed",
                        verifier.observedFingerprint(),
                        verifier.observedKeyType());
            }
            log.warn("SSH connection test failed for {}:{}: {}", config.host(), config.port(), ex.getMessage());
            return ConnectionTestResult.failed(
                    CODE_SSH_CONNECTION_FAILED,
                    "Could not connect to SSH server",
                    verifier.observedFingerprint(),
                    verifier.observedKeyType());
        } finally {
            if (session != null) {
                session.disconnect();
            }
        }
    }

    void streamOnce(StreamRuns.Run run, LogSource source, SshSourceConfig config, SourceSink onEvent,
                    Runnable onConnected) throws Exception {
        InetAddress resolved = resolveForStreaming(config, source);
        if (resolved == null) {
            uncheckedTargets.put(run, String.valueOf(source.getId()));
        }
        SshHostKeyVerifier verifier = SshHostKeyVerifier.verify(config.hostKeyFingerprint());
        Session session;
        try {
            session = openVerifiedSession(config, resolved, verifier);
        } catch (JSchException ex) {
            if (verifier.isMismatch()) {
                throw new CollectorException(
                        genericHealthMessage(CODE_HOST_KEY_MISMATCH),
                        CODE_HOST_KEY_MISMATCH,
                        ex);
            }
            if (verifier.isMatched() && isAuthFailure(ex)) {
                throw new CollectorException(
                        genericHealthMessage(CODE_SSH_AUTH_FAILED),
                        CODE_SSH_AUTH_FAILED,
                        ex);
            }
            log.warn("SSH connection failed for source {} ({}:{}): {}",
                    source.getId(), config.host(), config.port(), ex.getMessage());
            throw new CollectorException(
                    genericHealthMessage(CODE_SSH_CONNECTION_FAILED),
                    CODE_SSH_CONNECTION_FAILED,
                    ex);
        }

        String sourceId = String.valueOf(source.getId());
        run.attach(session::disconnect); // also ends its channel
        ChannelExec channel = (ChannelExec) session.openChannel("exec");
        channel.setCommand(config.buildCommand());
        channel.setInputStream(null);
        InputStream errStream = channel.getErrStream();

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(channel.getInputStream(), StandardCharsets.UTF_8))) {
            channel.connect(properties.getSsh().getConnectTimeoutMs());
            onConnected.run();
            String line;
            while (run.isActive() && (line = reader.readLine()) != null) {
                onEvent.accept(toEvent(source, config, line));
            }
            if (run.isActive() && !Thread.currentThread().isInterrupted()) {
                String stderr = readBounded(errStream);
                int exitStatus = channel.getExitStatus();
                if (exitStatus != 0 || !stderr.isBlank()) {
                    log.warn("SSH log command exited for source {} (status={}): {}",
                            sourceId, exitStatus, stderr);
                    throw new CollectorException(
                            genericHealthMessage(CODE_SSH_STREAM_FAILED),
                            CODE_SSH_STREAM_FAILED);
                }
            }
        } finally {
            if (channel.isConnected()) {
                channel.disconnect();
            }
            if (session.isConnected()) {
                session.disconnect();
            }
        }
    }

    /**
     * The name could be resolved when the source was saved, so one that cannot be now is a failed
     * connection and tried again. An address that is not allowed still ends the stream.
     */
    private InetAddress resolveForStreaming(SshSourceConfig config, LogSource source) {
        try {
            return targetPolicy.resolveAndRequireAllowed(config.host(), source.getWorkspaceId());
        } catch (SshTargetPolicy.UnresolvedTargetException ex) {
            throw new CollectorException(
                    genericHealthMessage(CODE_SSH_CONNECTION_FAILED), CODE_SSH_CONNECTION_FAILED, ex);
        }
    }

    private Session openVerifiedSession(
            SshSourceConfig config, InetAddress resolved, SshHostKeyVerifier verifier)
            throws JSchException {
        JSch jsch = new JSch();
        jsch.setHostKeyRepository(verifier);

        byte[] keyBytes = null;
        byte[] passphraseBytes = null;
        Session session = null;
        try {
            if (config.hasPrivateKey()) {
                keyBytes = config.privateKey().getBytes(StandardCharsets.UTF_8);
                passphraseBytes = config.passphrase() != null
                        ? config.passphrase().getBytes(StandardCharsets.UTF_8)
                        : null;
                try {
                    jsch.addIdentity("faultlens-ssh-key", keyBytes, null, passphraseBytes);
                } catch (JSchException ex) {
                    throw new CollectorException(
                            "Invalid SSH private key or passphrase", CODE_SSH_INVALID_KEY, ex);
                }
            }

            String connectHost = resolved != null ? resolved.getHostAddress() : config.host();
            session = jsch.getSession(config.username(), connectHost, config.port());
            session.setHostKeyAlias(config.host());
            if (config.hasPassword()) {
                session.setPassword(config.password());
            }
            session.setConfig("StrictHostKeyChecking", "yes");
            session.setConfig("PreferredAuthentications", preferredAuthentications(config));
            session.setServerAliveInterval(15000);
            session.setServerAliveCountMax(3);
            session.connect(properties.getSsh().getConnectTimeoutMs());
            return session;
        } catch (JSchException | RuntimeException ex) {
            if (session != null && session.isConnected()) {
                session.disconnect();
            }
            throw ex;
        } finally {
            // Clear key material from memory once the handshake has completed or failed.
            try {
                jsch.removeAllIdentity();
            } catch (JSchException ignored) {
                // ignore cleanup failure
            }
            if (keyBytes != null) {
                Arrays.fill(keyBytes, (byte) 0);
            }
            if (passphraseBytes != null) {
                Arrays.fill(passphraseBytes, (byte) 0);
            }
        }
    }

    static String genericHealthMessage(String errorCode) {
        if (errorCode == null) {
            return CODE_SSH_CONNECTION_FAILED + ": Could not connect to SSH server";
        }
        return switch (errorCode) {
            case CODE_HOST_KEY_MISMATCH ->
                    CODE_HOST_KEY_MISMATCH + ": server host key does not match the confirmed fingerprint";
            case CODE_SSH_AUTH_FAILED ->
                    CODE_SSH_AUTH_FAILED + ": SSH authentication failed";
            case CODE_SSH_INVALID_KEY ->
                    CODE_SSH_INVALID_KEY + ": Invalid SSH private key or passphrase";
            case SshTargetPolicy.CODE_TARGET_NOT_ALLOWED ->
                    SshTargetPolicy.CODE_TARGET_NOT_ALLOWED + ": " + SshTargetPolicy.MESSAGE_TARGET_NOT_ALLOWED;
            case CODE_SSH_STREAM_FAILED ->
                    CODE_SSH_STREAM_FAILED + ": Remote log stream ended unexpectedly";
            default ->
                    CODE_SSH_CONNECTION_FAILED + ": Could not connect to SSH server";
        };
    }

    private static long nextBackoff(long currentDelay, long maxDelay) {
        if (currentDelay >= maxDelay) {
            return maxDelay;
        }
        long doubled = currentDelay > maxDelay / 2 ? maxDelay : currentDelay * 2;
        return Math.min(maxDelay, doubled);
    }

    private static String preferredAuthentications(SshSourceConfig config) {
        if (config.hasPrivateKey() && config.hasPassword()) {
            return "publickey,password,keyboard-interactive";
        }
        if (config.hasPrivateKey()) {
            return "publickey";
        }
        return "password,keyboard-interactive";
    }

    private static boolean isAuthFailure(JSchException ex) {
        String message = ex.getMessage();
        if (message == null) {
            return false;
        }
        String lower = message.toLowerCase(Locale.ROOT);
        return lower.contains("auth fail") || lower.contains("auth cancel") || lower.contains("userauth");
    }

    private static String readBounded(InputStream stream) {
        if (stream == null) {
            return "";
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[256];
            int remaining = MAX_STDERR_BYTES;
            while (remaining > 0 && stream.available() > 0) {
                int read = stream.read(buf, 0, Math.min(buf.length, remaining));
                if (read <= 0) {
                    break;
                }
                out.write(buf, 0, read);
                remaining -= read;
            }
            return out.toString(StandardCharsets.UTF_8).trim();
        } catch (IOException ignored) {
            return "";
        }
    }

    private LogEventDto toEvent(LogSource source, SshSourceConfig config, String line) {
        return LogEventDto.builder()
                .id(UUID.randomUUID().toString())
                .source("ssh")
                .cluster(config.host())
                .containerName(config.mode() == SshSourceConfig.Mode.DOCKER ? config.containerId() : null)
                .serviceName(source.getName())
                .severity(Severity.INFO)
                .message(line)
                .rawLine(line)
                .timestamp(Instant.now())
                .labels(Map.of("sourceId", String.valueOf(source.getId())))
                .build();
    }

    private static void defaultSleepSeconds(long seconds) {
        try {
            Thread.sleep(seconds * 1000);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
