package com.faultlens.collector.mapper;

import com.faultlens.collector.adapter.SshHostKeyVerifier;
import com.faultlens.common.enums.LogSourceType;
import com.faultlens.common.exception.CollectorException;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Masks secret values in a log source's JSON config before it leaves the API, and restores them
 * when a client sends the mask back unchanged on update or connection test.
 *
 * <p>Restoring a stored secret is allowed only when the source type and target identity (host,
 * port, username — and for SSH sources also the pinned {@code hostKeyFingerprint}) match the
 * stored source. Changing any target attribute while sending a masked secret is rejected with
 * {@value #CODE_CREDENTIALS_REQUIRED} to prevent stored credential exfiltration via retargeting.
 *
 * <p>File paths ({@code privateKeyPath}, {@code kubeconfigPath}) are not secrets and stay visible
 * so users can edit them.
 */
public final class SourceConfigSecrets {
    /** Placeholder returned instead of a secret; sending it back keeps the stored value. */
    public static final String MASK = "••••••••";

    /** Error code returned when a client sends a masked secret after changing the target. */
    public static final String CODE_CREDENTIALS_REQUIRED = "SSH_CREDENTIALS_REQUIRED";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String[] SECRET_MARKERS = {
            "password", "passphrase", "secret", "token", "apikey", "credential", "privatekey"
    };

    private SourceConfigSecrets() {
    }

    /**
     * Returns true when a config key holds a secret value.
     */
    public static boolean isSecretKey(String key) {
        String normalized = key.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
        if (normalized.endsWith("path") || normalized.endsWith("file")) {
            return false;
        }
        for (String marker : SECRET_MARKERS) {
            if (normalized.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Replaces non-empty secret values with {@link #MASK}. Configs that are not a JSON object are
     * replaced by {@code "{}"}, because their contents cannot be inspected safely.
     */
    public static String mask(String configJson) {
        if (configJson == null || configJson.isBlank()) {
            return configJson;
        }
        ObjectNode root = parseObject(configJson);
        if (root == null) {
            return "{}";
        }
        maskRecursively(root);
        return write(root);
    }

    /**
     * Copies stored secrets into {@code incomingJson} wherever the client sent {@link #MASK} back,
     * provided host, port, and username are unchanged.
     */
    public static String restoreMasked(String incomingJson, String storedJson) {
        return restoreMasked(null, incomingJson, null, storedJson);
    }

    /**
     * Copies stored secrets into {@code incomingJson} wherever the client sent {@link #MASK} back,
     * provided the source type and target identity ({@code host}, {@code port}, {@code username},
     * and for {@link LogSourceType#SSH} also {@code hostKeyFingerprint}) match the stored source.
     *
     * @throws CollectorException with code {@value #CODE_CREDENTIALS_REQUIRED} when a mask is sent
     *     after retargeting the source
     */
    public static String restoreMasked(
            LogSourceType incomingType, String incomingJson, LogSourceType storedType, String storedJson) {
        if (incomingJson == null || incomingJson.isBlank() || !incomingJson.contains(MASK)) {
            return incomingJson;
        }
        ObjectNode incoming = parseObject(incomingJson);
        if (incoming == null || !containsMask(incoming)) {
            return incomingJson;
        }
        ObjectNode stored = storedJson == null ? null : parseObject(storedJson);
        if (!Objects.equals(incomingType, storedType)
                || stored == null
                || !targetMatches(incomingType, incoming, stored)) {
            throw new CollectorException(
                    "Re-enter credentials for the new target", CODE_CREDENTIALS_REQUIRED);
        }
        restoreRecursively(incoming, stored);
        return write(incoming);
    }

    private static boolean containsMask(ObjectNode node) {
        for (Map.Entry<String, JsonNode> field : node.properties()) {
            JsonNode value = field.getValue();
            if (value.isObject()) {
                if (containsMask((ObjectNode) value)) {
                    return true;
                }
            } else if (value.isTextual() && MASK.equals(value.asText())) {
                return true;
            }
        }
        return false;
    }

    private static boolean targetMatches(LogSourceType type, ObjectNode incoming, ObjectNode stored) {
        boolean isSsh = type == LogSourceType.SSH;
        NormalizedTarget incomingTarget = extractTarget(incoming, isSsh);
        NormalizedTarget storedTarget = extractTarget(stored, isSsh);
        if (!incomingTarget.equals(storedTarget)) {
            return false;
        }
        if (isSsh) {
            String incomingFp = normalizeFingerprint(textOrNull(incoming, "hostKeyFingerprint"));
            String storedFp = normalizeFingerprint(textOrNull(stored, "hostKeyFingerprint"));
            return Objects.equals(incomingFp, storedFp);
        }
        return true;
    }

    private record NormalizedTarget(String host, String port, String username, String dockerHost) {}

    private static NormalizedTarget extractTarget(ObjectNode node, boolean defaultSshPort) {
        String rawHost = textOrNull(node, "host");
        String rawPort = textOrNull(node, "port");
        String host = rawHost;
        String port = rawPort;

        if (host != null) {
            if (host.startsWith("[")) {
                int close = host.indexOf(']');
                if (close > 1) {
                    String inner = host.substring(1, close);
                    if (close == host.length() - 1) {
                        host = inner;
                    } else if (host.charAt(close + 1) == ':') {
                        if (port == null) {
                            port = host.substring(close + 2).trim();
                        }
                        host = inner;
                    }
                }
            } else if (port == null) {
                int firstColon = host.indexOf(':');
                int lastColon = host.lastIndexOf(':');
                if (firstColon > 0 && firstColon == lastColon) {
                    port = host.substring(firstColon + 1).trim();
                    host = host.substring(0, firstColon).trim();
                }
            }
            host = host.toLowerCase(Locale.ROOT);
        }

        if ((port == null || port.isEmpty()) && defaultSshPort) {
            port = "22";
        }
        String username = firstNonBlank(textOrNull(node, "username"), textOrNull(node, "user"));
        String dockerHost = textOrNull(node, "dockerHost");
        if (dockerHost != null) {
            dockerHost = dockerHost.toLowerCase(Locale.ROOT);
        }
        return new NormalizedTarget(host, port, username, dockerHost);
    }

    private static String normalizeFingerprint(String raw) {
        return raw == null ? null : SshHostKeyVerifier.normalizeFingerprint(raw);
    }

    private static String textOrNull(ObjectNode node, String field) {
        JsonNode val = node.get(field);
        if (val == null || val.isNull()) {
            return null;
        }
        String text = val.asText().trim();
        return text.isEmpty() ? null : text;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null ? a : b;
    }

    private static void maskRecursively(ObjectNode node) {
        Iterator<Map.Entry<String, JsonNode>> fields = node.properties().iterator();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            JsonNode value = field.getValue();
            if (value.isObject()) {
                maskRecursively((ObjectNode) value);
            } else if (isSecretKey(field.getKey()) && !value.isNull() && !value.asText().isEmpty()) {
                field.setValue(MAPPER.getNodeFactory().textNode(MASK));
            }
        }
    }

    private static void restoreRecursively(ObjectNode incoming, ObjectNode stored) {
        Iterator<Map.Entry<String, JsonNode>> fields = incoming.properties().iterator();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            JsonNode value = field.getValue();
            JsonNode storedValue = stored == null ? null : stored.get(field.getKey());
            if (value.isObject()) {
                restoreRecursively((ObjectNode) value, storedValue != null && storedValue.isObject()
                        ? (ObjectNode) storedValue : null);
            } else if (value.isTextual() && MASK.equals(value.asText())) {
                if (storedValue != null && !storedValue.isNull()) {
                    field.setValue(storedValue);
                } else {
                    fields.remove();
                }
            }
        }
    }

    private static ObjectNode parseObject(String json) {
        try {
            JsonNode node = MAPPER.readTree(json);
            return node instanceof ObjectNode objectNode ? objectNode : null;
        } catch (JacksonException ex) {
            return null;
        }
    }

    private static String write(JsonNode node) {
        try {
            return MAPPER.writeValueAsString(node);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Could not serialize source config", ex);
        }
    }
}
