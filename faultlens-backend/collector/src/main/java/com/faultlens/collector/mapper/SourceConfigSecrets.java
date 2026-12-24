package com.faultlens.collector.mapper;

import com.faultlens.collector.adapter.SshHostKeyVerifier;
import com.faultlens.common.crypto.SecretAad;
import com.faultlens.common.crypto.SecretCipher;
import com.faultlens.common.crypto.SecretDecryptionException;
import com.faultlens.common.enums.LogSourceType;
import com.faultlens.common.exception.CollectorException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Masks secret values in a log source's JSON config before it leaves the API, and restores them
 * when a client sends the mask back unchanged on update or connection test.
 *
 * <p>Restoring a stored secret is allowed only for top-level secret fields and only when the
 * source type and target identity (host, port, username — and for SSH sources also the pinned
 * {@code hostKeyFingerprint}) match the stored source. Any masked secret inside a nested object or
 * array, or after changing any target attribute, is rejected with
 * {@value #CODE_CREDENTIALS_REQUIRED} to prevent stored credential exfiltration via retargeting.
 *
 * <p>Secret keys must hold strings (or {@code null}) on create/update ({@link #validateSecretValues});
 * for legacy rows already in the database, encryption and re-encryption walkers also encrypt
 * non-text non-null scalars (numbers, booleans) as their JSON text (decryption returns them as
 * strings).
 *
 * <p>File paths ({@code privateKeyPath}, {@code kubeconfigPath}) are not secrets and stay visible
 * so users can edit them.
 */
public final class SourceConfigSecrets {
    /** Placeholder returned instead of a secret; sending it back keeps the stored value. */
    public static final String MASK = "••••••••";

    /** Error code returned when a client sends a masked secret after changing the target or in a nested/array slot. */
    public static final String CODE_CREDENTIALS_REQUIRED = "SSH_CREDENTIALS_REQUIRED";

    /** Error/health reason code when a stored secret cannot be decrypted. */
    public static final String CODE_SECRET_UNREADABLE = "SECRET_UNREADABLE";

    /** Error code returned when a source config fails structural/secret-type validation (400). */
    public static final String CODE_INVALID_SOURCE_CONFIG = "INVALID_SOURCE_CONFIG";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String[] SECRET_MARKERS = {
            "password", "passphrase", "secret", "token", "apikey", "credential", "privatekey"
    };

    private SourceConfigSecrets() {
    }

    /**
     * Returns true when a config key holds a secret value. This is the single rule shared by API
     * masking and at-rest encryption.
     */
    public static boolean isSecretKey(String key) {
        if (key == null) {
            return false;
        }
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

    /** Returns true when {@code configJson} contains any {@link #MASK} placeholder value. */
    public static boolean containsMask(String configJson) {
        if (configJson == null || configJson.isBlank() || !configJson.contains(MASK)) {
            return false;
        }
        ObjectNode root = parseObject(configJson);
        return root != null && containsMask(root);
    }

    /**
     * Validates that every secret key (as decided by {@link #isSecretKey}), inside objects or
     * arrays, holds only text or {@code null} (not a number or boolean scalar). Non-object JSON is
     * left to type-specific validation.
     *
     * @throws CollectorException with code {@value #CODE_INVALID_SOURCE_CONFIG} (HTTP 400) if a
     *     secret field holds a non-text, non-null scalar
     */
    public static void validateSecretValues(String configJson) {
        if (configJson == null || configJson.isBlank()) {
            return;
        }
        ObjectNode root = parseObject(configJson);
        if (root == null) {
            return;
        }
        validateSecretValues(root, "");
    }

    /**
     * Outcome of per-field re-encryption of a {@code log_sources.config} JSON document.
     *
     * @param updatedConfig the updated JSON if any field was encrypted or rotated
     * @param unreadableFields count of encrypted secret fields that could not be decrypted (left untouched)
     * @param errors safe error descriptions from {@link SecretDecryptionException} (no secret values)
     */
    public record ReencryptResult(Optional<String> updatedConfig, int unreadableFields, List<String> errors) {
        public boolean hasUnreadableFields() {
            return unreadableFields > 0;
        }
    }

    /**
     * Encrypts every non-empty secret value (as decided by {@link #isSecretKey}) in
     * {@code configJson} using {@code cipher} and AAD {@code log_source:<projectId>:<fieldPath>}.
     * Non-secret fields and {@code null} keep their original types. Textual secret values starting
     * with {@link SecretCipher#PREFIX} are still encrypted so a client-supplied literal value
     * starting with {@code enc:v1:} round-trips intact. Non-text, non-null scalars (numbers,
     * booleans) under a secret key are encrypted as their JSON text so legacy rows are protected
     * at rest (decryption returns them as strings).
     */
    public static String encryptSecrets(String configJson, Long projectId, SecretCipher cipher) {
        return encryptSecrets(configJson, projectId, cipher, false);
    }

    /**
     * Encrypts every non-empty secret value in {@code configJson} that does not already start with
     * {@link SecretCipher#PREFIX}, leaving existing ciphertexts byte-identical. Non-text, non-null
     * scalars under secret keys are encrypted as their JSON text. Used when persisting rows marked
     * {@code secretUnreadable} so unreadable ciphertexts are preserved while any plain-text secret
     * fields are still encrypted at rest.
     */
    public static String encryptUnencryptedSecrets(String configJson, Long projectId, SecretCipher cipher) {
        return encryptSecrets(configJson, projectId, cipher, true);
    }

    private static String encryptSecrets(
            String configJson, Long projectId, SecretCipher cipher, boolean skipAlreadyEncrypted) {
        if (configJson == null || configJson.isBlank()) {
            return configJson;
        }
        ObjectNode root = parseObject(configJson);
        if (root == null) {
            return configJson;
        }
        boolean[] changed = {false};
        encryptRecursively(root, "", projectId, cipher, skipAlreadyEncrypted, changed);
        return changed[0] ? write(root) : configJson;
    }

    /**
     * Decrypts every encrypted textual secret value (as decided by {@link #isSecretKey}) in
     * {@code configJson}. Legacy plain-text values not starting with {@link SecretCipher#PREFIX}
     * and {@code null} pass through unchanged; legacy non-text scalars that were encrypted as
     * their JSON text decrypt back as strings.
     *
     * @throws SecretDecryptionException when any encrypted secret cannot be decrypted
     */
    public static String decryptSecrets(String configJson, Long projectId, SecretCipher cipher) {
        if (configJson == null || configJson.isBlank()) {
            return configJson;
        }
        ObjectNode root = parseObject(configJson);
        if (root == null) {
            return configJson;
        }
        boolean[] changed = {false};
        decryptRecursively(root, "", projectId, cipher, changed);
        return changed[0] ? write(root) : configJson;
    }

    /**
     * Re-encrypts every secret value in {@code configJson} that is plain text, a legacy non-text
     * non-null scalar (encrypted as its JSON text), or encrypted with a non-current key id. Each
     * field is handled independently: an undecryptable ciphertext is left untouched and does not
     * stop other plain-text or rotatable secret fields in the same document from being encrypted.
     * Returns empty when no field changed.
     */
    public static Optional<String> reencryptSecrets(String configJson, Long projectId, SecretCipher cipher) {
        return reencryptSecretsWithReport(configJson, projectId, cipher).updatedConfig();
    }

    /**
     * Re-encrypts every secret value in {@code configJson} independently (including encrypting
     * legacy non-text non-null scalars as their JSON text) and reports both the updated JSON (if
     * any field changed) and any undecryptable fields skipped.
     */
    public static ReencryptResult reencryptSecretsWithReport(
            String configJson, Long projectId, SecretCipher cipher) {
        if (configJson == null || configJson.isBlank()) {
            return new ReencryptResult(Optional.empty(), 0, List.of());
        }
        ObjectNode root = parseObject(configJson);
        if (root == null) {
            return new ReencryptResult(Optional.empty(), 0, List.of());
        }
        boolean[] changed = {false};
        List<String> errors = new ArrayList<>();
        reencryptRecursively(root, "", projectId, cipher, changed, errors);
        Optional<String> updated = changed[0] ? Optional.of(write(root)) : Optional.empty();
        return new ReencryptResult(updated, errors.size(), List.copyOf(errors));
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
     * Copies top-level stored secrets into {@code incomingJson} wherever the client sent
     * {@link #MASK} back, provided host, port, and username are unchanged. Masked values inside
     * nested objects or arrays are refused.
     */
    public static String restoreMasked(String incomingJson, String storedJson) {
        return restoreMasked(null, incomingJson, null, storedJson);
    }

    /**
     * Copies top-level stored secrets into {@code incomingJson} wherever the client sent
     * {@link #MASK} back, provided no mask appears inside a nested object or array and the source
     * type and target identity ({@code host}, {@code port}, {@code username}, and for
     * {@link LogSourceType#SSH} also {@code hostKeyFingerprint}) match the stored source.
     *
     * @throws CollectorException with code {@value #CODE_CREDENTIALS_REQUIRED} when a mask appears
     *     inside a nested object or array, or is sent after retargeting the source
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
        if (containsNestedMask(incoming)) {
            throw new CollectorException(
                    "Masked secrets inside nested objects or arrays cannot be restored; re-enter the secret",
                    CODE_CREDENTIALS_REQUIRED);
        }
        ObjectNode stored = storedJson == null ? null : parseObject(storedJson);
        if (!Objects.equals(incomingType, storedType)
                || stored == null
                || !targetMatches(incomingType, incoming, stored)) {
            throw new CollectorException(
                    "Re-enter credentials for the new target", CODE_CREDENTIALS_REQUIRED);
        }
        restoreTopLevel(incoming, stored);
        return write(incoming);
    }

    private static boolean containsNestedMask(ObjectNode root) {
        for (Map.Entry<String, JsonNode> field : root.properties()) {
            JsonNode value = field.getValue();
            if (value.isObject() && containsMask((ObjectNode) value)) {
                return true;
            }
            if (value.isArray() && containsMask((ArrayNode) value)) {
                return true;
            }
        }
        return false;
    }

    private static void validateSecretValues(ObjectNode node, String prefix) {
        for (Map.Entry<String, JsonNode> field : node.properties()) {
            String path = prefix.isEmpty() ? field.getKey() : prefix + "." + field.getKey();
            JsonNode value = field.getValue();
            boolean secret = isSecretKey(field.getKey());
            if (value.isObject()) {
                validateSecretValues((ObjectNode) value, path);
            } else if (value.isArray()) {
                validateSecretValues((ArrayNode) value, path, secret);
            } else if (secret && !value.isNull() && !value.isTextual()) {
                throw new CollectorException(
                        "Secret field '" + path + "' must be a string", CODE_INVALID_SOURCE_CONFIG);
            }
        }
    }

    private static void validateSecretValues(ArrayNode array, String prefix, boolean secretElements) {
        for (int i = 0; i < array.size(); i++) {
            String path = prefix + "[" + i + "]";
            JsonNode value = array.get(i);
            if (value.isObject()) {
                validateSecretValues((ObjectNode) value, path);
            } else if (value.isArray()) {
                validateSecretValues((ArrayNode) value, path, secretElements);
            } else if (secretElements && !value.isNull() && !value.isTextual()) {
                throw new CollectorException(
                        "Secret field '" + path + "' must be a string", CODE_INVALID_SOURCE_CONFIG);
            }
        }
    }

    private static boolean containsMask(ObjectNode node) {
        for (Map.Entry<String, JsonNode> field : node.properties()) {
            JsonNode value = field.getValue();
            if (value.isObject()) {
                if (containsMask((ObjectNode) value)) {
                    return true;
                }
            } else if (value.isArray()) {
                if (containsMask((ArrayNode) value)) {
                    return true;
                }
            } else if (value.isTextual() && MASK.equals(value.asText())) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsMask(ArrayNode array) {
        for (int i = 0; i < array.size(); i++) {
            JsonNode value = array.get(i);
            if (value.isObject()) {
                if (containsMask((ObjectNode) value)) {
                    return true;
                }
            } else if (value.isArray()) {
                if (containsMask((ArrayNode) value)) {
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
        if (val == null || val.isNull() || val.isObject() || val.isArray()) {
            return null;
        }
        String text = (val.isTextual() ? val.asText() : val.toString()).trim();
        return text.isEmpty() ? null : text;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null ? a : b;
    }

    private static void maskRecursively(ObjectNode node) {
        for (Map.Entry<String, JsonNode> field : node.properties()) {
            JsonNode value = field.getValue();
            boolean secret = isSecretKey(field.getKey());
            if (value.isObject()) {
                maskRecursively((ObjectNode) value);
            } else if (value.isArray()) {
                maskRecursively((ArrayNode) value, secret);
            } else if (secret && !value.isNull()) {
                if (!value.isTextual() || !value.asText().isEmpty()) {
                    field.setValue(MAPPER.getNodeFactory().textNode(MASK));
                }
            }
        }
    }

    private static void maskRecursively(ArrayNode array, boolean secretElements) {
        for (int i = 0; i < array.size(); i++) {
            JsonNode value = array.get(i);
            if (value.isObject()) {
                maskRecursively((ObjectNode) value);
            } else if (value.isArray()) {
                maskRecursively((ArrayNode) value, secretElements);
            } else if (secretElements && !value.isNull()) {
                if (!value.isTextual() || !value.asText().isEmpty()) {
                    array.set(i, MAPPER.getNodeFactory().textNode(MASK));
                }
            }
        }
    }

    private static void restoreTopLevel(ObjectNode incoming, ObjectNode stored) {
        Iterator<Map.Entry<String, JsonNode>> fields = incoming.properties().iterator();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            JsonNode value = field.getValue();
            if (value.isTextual() && MASK.equals(value.asText())) {
                JsonNode storedValue = stored.get(field.getKey());
                if (storedValue != null && !storedValue.isNull()) {
                    field.setValue(storedValue);
                } else {
                    fields.remove();
                }
            }
        }
    }

    private static void encryptRecursively(
            ObjectNode node, String prefix, Long projectId, SecretCipher cipher,
            boolean skipAlreadyEncrypted, boolean[] changed) {
        for (Map.Entry<String, JsonNode> field : node.properties()) {
            String path = prefix.isEmpty() ? field.getKey() : prefix + "." + field.getKey();
            JsonNode value = field.getValue();
            boolean secret = isSecretKey(field.getKey());
            if (value.isObject()) {
                encryptRecursively((ObjectNode) value, path, projectId, cipher, skipAlreadyEncrypted, changed);
            } else if (value.isArray()) {
                encryptRecursively((ArrayNode) value, path, projectId, cipher, secret, skipAlreadyEncrypted, changed);
            } else if (secret && !value.isNull()) {
                String raw = scalarToSecretText(value);
                if (!raw.isEmpty() && !(skipAlreadyEncrypted && value.isTextual() && SecretCipher.isEncrypted(raw))) {
                    if (projectId == null) {
                        throw new IllegalStateException("Cannot encrypt log source secrets without projectId");
                    }
                    String encrypted = cipher.encrypt(raw, SecretAad.logSource(projectId, path));
                    field.setValue(MAPPER.getNodeFactory().textNode(encrypted));
                    changed[0] = true;
                }
            }
        }
    }

    private static void encryptRecursively(
            ArrayNode array, String prefix, Long projectId, SecretCipher cipher,
            boolean secretElements, boolean skipAlreadyEncrypted, boolean[] changed) {
        for (int i = 0; i < array.size(); i++) {
            String path = prefix + "[" + i + "]";
            JsonNode value = array.get(i);
            if (value.isObject()) {
                encryptRecursively((ObjectNode) value, path, projectId, cipher, skipAlreadyEncrypted, changed);
            } else if (value.isArray()) {
                encryptRecursively((ArrayNode) value, path, projectId, cipher, secretElements, skipAlreadyEncrypted, changed);
            } else if (secretElements && !value.isNull()) {
                String raw = scalarToSecretText(value);
                if (!raw.isEmpty() && !(skipAlreadyEncrypted && value.isTextual() && SecretCipher.isEncrypted(raw))) {
                    if (projectId == null) {
                        throw new IllegalStateException("Cannot encrypt log source secrets without projectId");
                    }
                    String encrypted = cipher.encrypt(raw, SecretAad.logSource(projectId, path));
                    array.set(i, MAPPER.getNodeFactory().textNode(encrypted));
                    changed[0] = true;
                }
            }
        }
    }

    private static void decryptRecursively(
            ObjectNode node, String prefix, Long projectId, SecretCipher cipher, boolean[] changed) {
        for (Map.Entry<String, JsonNode> field : node.properties()) {
            String path = prefix.isEmpty() ? field.getKey() : prefix + "." + field.getKey();
            JsonNode value = field.getValue();
            boolean secret = isSecretKey(field.getKey());
            if (value.isObject()) {
                decryptRecursively((ObjectNode) value, path, projectId, cipher, changed);
            } else if (value.isArray()) {
                decryptRecursively((ArrayNode) value, path, projectId, cipher, secret, changed);
            } else if (secret && value.isTextual() && SecretCipher.isEncrypted(value.asText())) {
                if (projectId == null) {
                    throw new SecretDecryptionException("Cannot decrypt log source secret without projectId");
                }
                String decrypted = cipher.decrypt(value.asText(), SecretAad.logSource(projectId, path));
                field.setValue(MAPPER.getNodeFactory().textNode(decrypted));
                changed[0] = true;
            }
        }
    }

    private static void decryptRecursively(
            ArrayNode array, String prefix, Long projectId, SecretCipher cipher,
            boolean secretElements, boolean[] changed) {
        for (int i = 0; i < array.size(); i++) {
            String path = prefix + "[" + i + "]";
            JsonNode value = array.get(i);
            if (value.isObject()) {
                decryptRecursively((ObjectNode) value, path, projectId, cipher, changed);
            } else if (value.isArray()) {
                decryptRecursively((ArrayNode) value, path, projectId, cipher, secretElements, changed);
            } else if (secretElements && value.isTextual() && SecretCipher.isEncrypted(value.asText())) {
                if (projectId == null) {
                    throw new SecretDecryptionException("Cannot decrypt log source secret without projectId");
                }
                String decrypted = cipher.decrypt(value.asText(), SecretAad.logSource(projectId, path));
                array.set(i, MAPPER.getNodeFactory().textNode(decrypted));
                changed[0] = true;
            }
        }
    }

    private static void reencryptRecursively(
            ObjectNode node, String prefix, Long projectId, SecretCipher cipher,
            boolean[] changed, List<String> errors) {
        for (Map.Entry<String, JsonNode> field : node.properties()) {
            String path = prefix.isEmpty() ? field.getKey() : prefix + "." + field.getKey();
            JsonNode value = field.getValue();
            boolean secret = isSecretKey(field.getKey());
            if (value.isObject()) {
                reencryptRecursively((ObjectNode) value, path, projectId, cipher, changed, errors);
            } else if (value.isArray()) {
                reencryptRecursively((ArrayNode) value, path, projectId, cipher, secret, changed, errors);
            } else if (secret && !value.isNull()) {
                String raw = scalarToSecretText(value);
                if (raw.isEmpty() || (value.isTextual() && cipher.isEncryptedWithCurrentKey(raw))) {
                    continue;
                }
                try {
                    if (projectId == null) {
                        throw new SecretDecryptionException("Cannot re-encrypt log source secret without projectId");
                    }
                    String aad = SecretAad.logSource(projectId, path);
                    String plain = (value.isTextual() && SecretCipher.isEncrypted(raw))
                            ? cipher.decrypt(raw, aad)
                            : raw;
                    field.setValue(MAPPER.getNodeFactory().textNode(cipher.encrypt(plain, aad)));
                    changed[0] = true;
                } catch (SecretDecryptionException ex) {
                    errors.add(ex.getMessage());
                }
            }
        }
    }

    private static void reencryptRecursively(
            ArrayNode array, String prefix, Long projectId, SecretCipher cipher,
            boolean secretElements, boolean[] changed, List<String> errors) {
        for (int i = 0; i < array.size(); i++) {
            String path = prefix + "[" + i + "]";
            JsonNode value = array.get(i);
            if (value.isObject()) {
                reencryptRecursively((ObjectNode) value, path, projectId, cipher, changed, errors);
            } else if (value.isArray()) {
                reencryptRecursively((ArrayNode) value, path, projectId, cipher, secretElements, changed, errors);
            } else if (secretElements && !value.isNull()) {
                String raw = scalarToSecretText(value);
                if (raw.isEmpty() || (value.isTextual() && cipher.isEncryptedWithCurrentKey(raw))) {
                    continue;
                }
                try {
                    if (projectId == null) {
                        throw new SecretDecryptionException("Cannot re-encrypt log source secret without projectId");
                    }
                    String aad = SecretAad.logSource(projectId, path);
                    String plain = (value.isTextual() && SecretCipher.isEncrypted(raw))
                            ? cipher.decrypt(raw, aad)
                            : raw;
                    array.set(i, MAPPER.getNodeFactory().textNode(cipher.encrypt(plain, aad)));
                    changed[0] = true;
                } catch (SecretDecryptionException ex) {
                    errors.add(ex.getMessage());
                }
            }
        }
    }

    private static String scalarToSecretText(JsonNode value) {
        return value.isTextual() ? value.asText() : value.toString();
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
