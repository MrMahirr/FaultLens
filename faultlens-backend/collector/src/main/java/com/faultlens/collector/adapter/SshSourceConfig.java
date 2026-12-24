package com.faultlens.collector.adapter;

import com.faultlens.common.exception.CollectorException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Validated SSH log source configuration and safe remote command builder.
 *
 * <p>Enforces three security invariants:
 * <ol>
 *   <li>No server-local key files ({@code privateKeyPath} is rejected; {@code privateKey} must be
 *       PEM/OpenSSH key content).</li>
 *   <li>Strict host key pinning ({@code hostKeyFingerprint} is required when persisting or
 *       streaming; optional only during connection testing so the UI can probe and confirm it).</li>
 *   <li>Zero shell injection ({@code mode=file} allows only safe absolute paths; {@code mode=docker}
 *       allows only valid Docker container IDs/names).</li>
 * </ol>
 */
public record SshSourceConfig(
        String host,
        int port,
        String username,
        String password,
        String privateKey,
        String passphrase,
        String hostKeyFingerprint,
        Mode mode,
        String logFilePath,
        String containerId) {

    public enum Mode {
        FILE,
        DOCKER
    }

    /** Error reason reported on legacy SSH sources that do not yet have a confirmed host key. */
    public static final String HOST_KEY_NOT_CONFIRMED_REASON =
            "host key not confirmed, test the source and confirm the fingerprint";

    public static final String CODE_INVALID_CONFIG = "INVALID_SSH_CONFIG";
    public static final String CODE_HOST_KEY_REQUIRED = "SSH_HOST_KEY_REQUIRED";
    public static final String CODE_INVALID_HOST_KEY = "INVALID_SSH_HOST_KEY";
    public static final String CODE_PRIVATE_KEY_PATH_NOT_ALLOWED = "SSH_PRIVATE_KEY_PATH_NOT_ALLOWED";

    /** Absolute path with only safe filename/glob chars, no whitespace or other shell metacharacters. */
    public static final Pattern SAFE_FILE_PATH = Pattern.compile("^/[A-Za-z0-9._/*-]{1,1023}$");
    /** Valid Docker container ID or name (never starts with a dash). */
    public static final Pattern SAFE_CONTAINER_ID = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}$");
    private static final Pattern SAFE_HOST = Pattern.compile("^[A-Za-z0-9._:-]{1,255}$");
    private static final Pattern SAFE_USERNAME = Pattern.compile("^[A-Za-z0-9._@+-]{1,128}$");

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    /**
     * Parses and validates config for creating or updating an SSH source: {@code hostKeyFingerprint}
     * is mandatory.
     */
    public static SshSourceConfig parseForPersistence(String configJson) {
        return parse(configJson, true, false);
    }

    /**
     * Parses and validates config for testing connectivity: {@code hostKeyFingerprint} is optional
     * (so the adapter can probe it without authenticating), while all other fields are strictly
     * validated.
     */
    public static SshSourceConfig parseForTest(String configJson) {
        return parse(configJson, false, false);
    }

    /**
     * Parses and validates an already-persisted SSH source before streaming: missing
     * {@code hostKeyFingerprint} fails with {@link #HOST_KEY_NOT_CONFIRMED_REASON}, and missing
     * {@code mode} defaults to {@link Mode#FILE} only if the path passes validation.
     */
    public static SshSourceConfig parseForStreaming(String configJson) {
        return parse(configJson, true, true);
    }

    private static SshSourceConfig parse(String configJson, boolean requireHostKey, boolean streaming) {
        Map<String, String> raw = parseJson(configJson);

        if (hasText(raw.get("privateKeyPath"))) {
            throw new CollectorException(
                    "privateKeyPath is not supported; provide the private key content in privateKey instead",
                    CODE_PRIVATE_KEY_PATH_NOT_ALLOWED);
        }

        HostAndPort hostAndPort = parseHostAndPort(raw.get("host"), raw.get("port"));
        String username = validateUsername(firstNonBlank(raw.get("username"), raw.get("user")));

        String privateKey = normalizePrivateKey(raw.get("privateKey"));
        String passphrase = raw.get("passphrase");
        String password = raw.get("password");
        if (!hasText(privateKey) && !hasText(password)) {
            throw new CollectorException(
                    "SSH authentication requires either password or privateKey", CODE_INVALID_CONFIG);
        }
        if (hasText(privateKey)) {
            validatePrivateKey(privateKey);
        }

        String rawFingerprint = raw.get("hostKeyFingerprint");
        String fingerprint = null;
        if (hasText(rawFingerprint)) {
            fingerprint = validateFingerprint(rawFingerprint);
        } else if (requireHostKey) {
            String message = streaming
                    ? HOST_KEY_NOT_CONFIRMED_REASON
                    : "SSH hostKeyFingerprint is required; test the connection and confirm the server fingerprint";
            throw new CollectorException(message, CODE_HOST_KEY_REQUIRED);
        }

        Mode mode = parseMode(raw.get("mode"));
        String logFilePath = null;
        String containerId = null;
        if (mode == Mode.FILE) {
            String rawPath = firstNonBlank(raw.get("logFilePath"), raw.get("path"));
            logFilePath = validateFilePath(rawPath);
        } else {
            containerId = validateContainerId(raw.get("containerId"));
        }

        return new SshSourceConfig(
                hostAndPort.host(),
                hostAndPort.port(),
                username,
                hasText(password) ? password : null,
                hasText(privateKey) ? privateKey : null,
                passphrase != null && !passphrase.isEmpty() ? passphrase : null,
                fingerprint,
                mode,
                logFilePath,
                containerId);
    }

    /**
     * Builds the remote command to stream logs without shell injection.
     */
    public String buildCommand() {
        return switch (mode) {
            case FILE -> "tail -F -n 0 -- " + validateFilePath(logFilePath);
            case DOCKER -> "docker logs --follow --since 0s --timestamps "
                    + validateContainerId(containerId) + " 2>&1";
        };
    }

    public boolean hasPrivateKey() {
        return hasText(privateKey);
    }

    public boolean hasPassword() {
        return hasText(password);
    }

    public boolean hasHostKeyFingerprint() {
        return hasText(hostKeyFingerprint);
    }

    /**
     * Validates a remote log file path for {@code mode=file}.
     */
    public static String validateFilePath(String rawPath) {
        if (!hasText(rawPath)) {
            throw new CollectorException(
                    "SSH logFilePath is required in file mode", CODE_INVALID_CONFIG);
        }
        String trimmed = rawPath.trim();
        if (!SAFE_FILE_PATH.matcher(trimmed).matches() || trimmed.contains("..") || trimmed.endsWith("/")) {
            throw new CollectorException(
                    "Invalid SSH logFilePath: must be an absolute path using only [A-Za-z0-9._/*-] without '..'",
                    CODE_INVALID_CONFIG);
        }
        return trimmed;
    }

    /**
     * Validates a Docker container ID or name for {@code mode=docker}.
     */
    public static String validateContainerId(String rawContainerId) {
        if (!hasText(rawContainerId)) {
            throw new CollectorException(
                    "SSH containerId is required in docker mode", CODE_INVALID_CONFIG);
        }
        String trimmed = rawContainerId.trim();
        if (!SAFE_CONTAINER_ID.matcher(trimmed).matches()) {
            throw new CollectorException(
                    "Invalid SSH containerId: must match ^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}$",
                    CODE_INVALID_CONFIG);
        }
        return trimmed;
    }

    /**
     * Validates OpenSSH SHA-256 fingerprint format and returns the normalized value.
     */
    public static String validateFingerprint(String rawFingerprint) {
        if (!hasText(rawFingerprint)) {
            throw new CollectorException("SSH hostKeyFingerprint is required", CODE_HOST_KEY_REQUIRED);
        }
        String normalized = SshHostKeyVerifier.normalizeFingerprint(rawFingerprint);
        if (!SshHostKeyVerifier.isValidFingerprint(normalized)) {
            throw new CollectorException(
                    "Invalid SSH hostKeyFingerprint: expected OpenSSH SHA256:<base64> format",
                    CODE_INVALID_HOST_KEY);
        }
        return normalized;
    }

    /**
     * Validates that {@code privateKey} contains PEM/OpenSSH key content rather than a file path.
     */
    public static String validatePrivateKey(String rawKey) {
        String normalized = normalizePrivateKey(rawKey);
        if (!hasText(normalized)
                || !normalized.contains("-----BEGIN ")
                || !normalized.contains("-----END ")) {
            throw new CollectorException(
                    "Invalid SSH privateKey: provide PEM or OpenSSH private key content, not a file path",
                    CODE_INVALID_CONFIG);
        }
        return normalized;
    }

    private static Mode parseMode(String rawMode) {
        if (!hasText(rawMode)) {
            return Mode.FILE;
        }
        return switch (rawMode.trim().toLowerCase(Locale.ROOT)) {
            case "file" -> Mode.FILE;
            case "docker" -> Mode.DOCKER;
            default -> throw new CollectorException(
                    "Invalid SSH mode: expected 'file' or 'docker'", CODE_INVALID_CONFIG);
        };
    }

    private static String validateUsername(String rawUsername) {
        if (!hasText(rawUsername)) {
            throw new CollectorException("SSH username is required", CODE_INVALID_CONFIG);
        }
        String trimmed = rawUsername.trim();
        if (!SAFE_USERNAME.matcher(trimmed).matches()) {
            throw new CollectorException("Invalid SSH username", CODE_INVALID_CONFIG);
        }
        return trimmed;
    }

    public record HostAndPort(String host, int port) {}

    /**
     * Parses and normalizes an SSH host and port, stripping brackets from IPv6 literals
     * ({@code [::1]} or {@code [::1]:2222}) and splitting legacy {@code host:port} when no
     * separate port field was provided.
     */
    public static HostAndPort parseHostAndPort(String rawHost, String rawPort) {
        if (!hasText(rawHost)) {
            throw new CollectorException("SSH host is required", CODE_INVALID_CONFIG);
        }
        String host = rawHost.trim();
        String portStr = hasText(rawPort) ? rawPort.trim() : null;

        if (host.startsWith("[")) {
            int close = host.indexOf(']');
            if (close <= 1) {
                throw new CollectorException("Invalid SSH host", CODE_INVALID_CONFIG);
            }
            String inner = host.substring(1, close);
            if (close == host.length() - 1) {
                host = inner;
            } else if (host.charAt(close + 1) == ':') {
                String embeddedPort = host.substring(close + 2);
                if (portStr == null) {
                    portStr = embeddedPort;
                } else if (!embeddedPort.equals(portStr)) {
                    throw new CollectorException("Invalid SSH host", CODE_INVALID_CONFIG);
                }
                host = inner;
            } else {
                throw new CollectorException("Invalid SSH host", CODE_INVALID_CONFIG);
            }
        } else if (portStr == null) {
            int firstColon = host.indexOf(':');
            int lastColon = host.lastIndexOf(':');
            if (firstColon > 0 && firstColon == lastColon) {
                portStr = host.substring(firstColon + 1);
                host = host.substring(0, firstColon);
            }
        }

        if (!hasText(host) || !SAFE_HOST.matcher(host).matches()) {
            throw new CollectorException("Invalid SSH host", CODE_INVALID_CONFIG);
        }

        int port = 22;
        if (portStr != null) {
            try {
                port = Integer.parseInt(portStr);
            } catch (NumberFormatException ex) {
                throw new CollectorException("Invalid SSH port: must be between 1 and 65535", CODE_INVALID_CONFIG);
            }
            if (port < 1 || port > 65535) {
                throw new CollectorException("Invalid SSH port: must be between 1 and 65535", CODE_INVALID_CONFIG);
            }
        }
        return new HostAndPort(host, port);
    }

    private static String normalizePrivateKey(String rawKey) {
        if (rawKey == null) {
            return null;
        }
        String normalized = rawKey.replace("\r\n", "\n").replace("\r", "\n").trim();
        return normalized.isEmpty() ? null : normalized + "\n";
    }

    private static Map<String, String> parseJson(String json) {
        if (!hasText(json)) {
            throw new CollectorException("SSH source config is required", CODE_INVALID_CONFIG);
        }
        try {
            JsonNode root = OBJECT_MAPPER.readTree(json);
            if (!(root instanceof ObjectNode objectNode)) {
                throw new CollectorException("SSH source config must be a JSON object", CODE_INVALID_CONFIG);
            }
            Map<String, String> map = new HashMap<>();
            objectNode.properties().forEach(entry -> {
                JsonNode val = entry.getValue();
                if (val != null && !val.isNull()) {
                    map.put(entry.getKey(), val.asText());
                }
            });
            return map;
        } catch (CollectorException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new CollectorException("Invalid SSH source config", CODE_INVALID_CONFIG, ex);
        }
    }

    private static String firstNonBlank(String a, String b) {
        return hasText(a) ? a : b;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    @Override
    public String toString() {
        return "SshSourceConfig[host=" + host
                + ", port=" + port
                + ", username=" + username
                + ", auth=" + (hasPrivateKey() ? "privateKey" : "password")
                + ", hostKeyFingerprint=" + hostKeyFingerprint
                + ", mode=" + mode
                + ", target=" + (mode == Mode.DOCKER ? containerId : logFilePath)
                + "]";
    }
}
