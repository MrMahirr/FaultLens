package com.faultlens.common.crypto;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Authenticated encryption at rest for stored secrets (P11 / 22A).
 *
 * <p>Uses AES-256-GCM with a fresh 12-byte {@link SecureRandom} nonce per encryption, a 128-bit
 * authentication tag, and caller-supplied AAD binding each ciphertext to its owning row and field.
 *
 * <p>Wire format: {@code enc:v1:<keyId>:<base64url(nonce|ciphertext|tag)>} (unpadded base64url).
 *
 * <p>Key rotation: the current key encrypts every write; optional old keys ({@code id:base64key})
 * are used only for decryption until {@code SecretReencryptionJob} re-encrypts existing rows to
 * {@link #currentKeyId()}.
 */
public final class SecretCipher {
    public static final String PREFIX = "enc:v1:";
    public static final String DEFAULT_KEY_ID = "k1";
    /** Key id used exclusively with the fixed development-only fallback key in {@code dev}/{@code local}/{@code test}. */
    public static final String DEV_KEY_ID = "dev";

    private static final Logger log = LoggerFactory.getLogger(SecretCipher.class);
    private static final String ALGORITHM = "AES";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int TAG_BYTES = TAG_BITS / 8;
    private static final int MIN_PAYLOAD_BYTES = NONCE_BYTES + TAG_BYTES;
    private static final Pattern KEY_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,32}$");

    /**
     * Fixed, clearly-labelled development-only key used only when {@code SECRETS_ENCRYPTION_KEY}
     * is unset and one of the {@code dev}, {@code local}, or {@code test} profiles is active.
     * Never derived from {@code JWT_SECRET}, never persisted, and rejected outside dev/local/test
     * (except as an old decryption key under id {@value #DEV_KEY_ID} for migrating dev-encrypted
     * rows).
     */
    static final byte[] DEV_ONLY_INSECURE_KEY =
            "faultlens-dev-only-secrets-key!!".getBytes(StandardCharsets.UTF_8);

    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();

    private final String currentKeyId;
    private final SecretKey currentKey;
    private final Map<String, SecretKey> keysById;
    private final SecureRandom secureRandom;

    public SecretCipher(String currentKeyId, byte[] currentKeyBytes) {
        this(currentKeyId, currentKeyBytes, Map.of());
    }

    public SecretCipher(String currentKeyId, byte[] currentKeyBytes, Map<String, byte[]> oldKeys) {
        validateKeyId(currentKeyId, "SECRETS_ENCRYPTION_KEY_ID");
        validateKeyBytes(currentKeyBytes, "SECRETS_ENCRYPTION_KEY");
        this.currentKeyId = currentKeyId;
        this.currentKey = new SecretKeySpec(currentKeyBytes.clone(), ALGORITHM);

        Map<String, SecretKey> keyring = new LinkedHashMap<>();
        keyring.put(currentKeyId, this.currentKey);
        if (oldKeys != null) {
            for (Map.Entry<String, byte[]> entry : oldKeys.entrySet()) {
                String oldId = entry.getKey();
                validateKeyId(oldId, "SECRETS_ENCRYPTION_OLD_KEYS key id");
                if (keyring.containsKey(oldId)) {
                    throw new IllegalStateException(
                            "Duplicate secrets encryption key id '" + oldId + "'");
                }
                validateKeyBytes(entry.getValue(), "SECRETS_ENCRYPTION_OLD_KEYS[" + oldId + "]");
                keyring.put(oldId, new SecretKeySpec(entry.getValue().clone(), ALGORITHM));
            }
        }
        this.keysById = Collections.unmodifiableMap(keyring);
        this.secureRandom = new SecureRandom();
    }

    /**
     * Builds a {@link SecretCipher} from environment/configuration properties.
     *
     * <p>Unless {@code allowDevFallback} is {@code true} (only in the {@code dev}, {@code local},
     * or {@code test} Spring profiles), {@code SECRETS_ENCRYPTION_KEY} is mandatory, must decode to
     * exactly 32 bytes, and must not be the development fallback key. Outside dev/local/test, the
     * development fallback key is also rejected in {@code SECRETS_ENCRYPTION_OLD_KEYS} unless it
     * is placed under key id {@value #DEV_KEY_ID} (the documented recovery path for re-encrypting
     * rows written under the dev key, which logs a {@code WARN}).
     *
     * <p>When {@code allowDevFallback} is {@code true}, an unset key logs a clear warning and falls
     * back to {@link #DEV_ONLY_INSECURE_KEY} under key id {@value #DEV_KEY_ID}; an explicitly
     * provided invalid key still fails startup in every profile.
     */
    public static SecretCipher fromConfig(
            String keyBase64, String keyId, String oldKeysSpec, boolean allowDevFallback) {
        Map<String, byte[]> oldKeys = parseOldKeys(oldKeysSpec);
        if (!allowDevFallback) {
            for (Map.Entry<String, byte[]> entry : oldKeys.entrySet()) {
                if (Arrays.equals(entry.getValue(), DEV_ONLY_INSECURE_KEY)) {
                    if (DEV_KEY_ID.equals(entry.getKey())) {
                        log.warn("SECRETS_ENCRYPTION_OLD_KEYS contains the development fallback key under "
                                + "key id '{}' for dev-key recovery. Remove '{}' from SECRETS_ENCRYPTION_OLD_KEYS "
                                + "once SecretReencryptionJob logs 0 remaining/skipped rows.",
                                DEV_KEY_ID, DEV_KEY_ID);
                    } else {
                        throw new IllegalStateException(
                                "SECRETS_ENCRYPTION_OLD_KEYS must not contain the development fallback key under "
                                        + "key id '" + entry.getKey() + "' outside dev/local/test profiles "
                                        + "(only key id '" + DEV_KEY_ID + "' is permitted for dev-key recovery)");
                    }
                }
            }
        }
        if (keyBase64 == null || keyBase64.isBlank()) {
            if (!allowDevFallback) {
                throw new IllegalStateException(
                        "SECRETS_ENCRYPTION_KEY is required outside dev/local/test profiles "
                                + "(generate a 32-byte base64 key with: openssl rand -base64 32)");
            }
            log.warn("SECRETS_ENCRYPTION_KEY is not set: using the fixed development-only encryption key "
                    + "(keyId='{}', dev/local/test profile active). Stored secrets are NOT protected against anyone "
                    + "with access to the source code. Set SECRETS_ENCRYPTION_KEY (openssl rand -base64 32) in production.",
                    DEV_KEY_ID);
            return new SecretCipher(DEV_KEY_ID, DEV_ONLY_INSECURE_KEY, oldKeys);
        }

        String effectiveKeyId = (keyId == null || keyId.isBlank()) ? DEFAULT_KEY_ID : keyId.trim();
        byte[] keyBytes = decodeBase64Key(keyBase64.trim(), "SECRETS_ENCRYPTION_KEY");
        if (!allowDevFallback && Arrays.equals(keyBytes, DEV_ONLY_INSECURE_KEY)) {
            throw new IllegalStateException(
                    "SECRETS_ENCRYPTION_KEY must not be the development fallback key outside dev/local/test profiles");
        }
        return new SecretCipher(effectiveKeyId, keyBytes, oldKeys);
    }

    public String currentKeyId() {
        return currentKeyId;
    }

    /** Returns {@code true} when {@code value} carries the {@value #PREFIX} encrypted envelope prefix. */
    public static boolean isEncrypted(String value) {
        return value != null && value.startsWith(PREFIX);
    }

    /**
     * Extracts the key id from an encrypted envelope, or empty if {@code value} is not a
     * structurally valid {@code enc:v1:<keyId>:<payload>} string.
     */
    public static Optional<String> keyIdOf(String value) {
        if (!isEncrypted(value)) {
            return Optional.empty();
        }
        String rest = value.substring(PREFIX.length());
        int sep = rest.indexOf(':');
        if (sep <= 0 || sep == rest.length() - 1 || rest.indexOf(':', sep + 1) != -1) {
            return Optional.empty();
        }
        String keyId = rest.substring(0, sep);
        return KEY_ID_PATTERN.matcher(keyId).matches() ? Optional.of(keyId) : Optional.empty();
    }

    /**
     * Returns {@code true} when {@code value} is encrypted with {@link #currentKeyId()} and needs no
     * re-encryption.
     */
    public boolean isEncryptedWithCurrentKey(String value) {
        return keyIdOf(value).map(currentKeyId::equals).orElse(false);
    }

    /**
     * Encrypts {@code plaintext} with the current key, a fresh 12-byte nonce, and {@code aad}.
     */
    public String encrypt(String plaintext, String aad) {
        Objects.requireNonNull(plaintext, "plaintext must not be null");
        requireAad(aad);
        byte[] nonce = new byte[NONCE_BYTES];
        secureRandom.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, currentKey, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            byte[] ciphertextAndTag = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));

            byte[] payload = new byte[NONCE_BYTES + ciphertextAndTag.length];
            System.arraycopy(nonce, 0, payload, 0, NONCE_BYTES);
            System.arraycopy(ciphertextAndTag, 0, payload, NONCE_BYTES, ciphertextAndTag.length);
            return PREFIX + currentKeyId + ":" + URL_ENCODER.encodeToString(payload);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("AES-GCM encryption failed", ex);
        }
    }

    /**
     * Decrypts an {@code enc:v1:<keyId>:<payload>} value using the key identified by {@code keyId}
     * and verifies {@code aad} and the 128-bit GCM tag.
     *
     * @throws SecretDecryptionException on any format, key, AAD, or authentication failure (never
     *     containing the plaintext or ciphertext)
     */
    public String decrypt(String ciphertext, String aad) {
        if (ciphertext == null || !ciphertext.startsWith(PREFIX)) {
            throw new SecretDecryptionException("Encrypted secret is missing the expected version prefix");
        }
        if (aad == null || aad.isBlank()) {
            throw new SecretDecryptionException("AAD context is required to decrypt a secret");
        }
        String rest = ciphertext.substring(PREFIX.length());
        int sep = rest.indexOf(':');
        if (sep <= 0 || sep == rest.length() - 1 || rest.indexOf(':', sep + 1) != -1) {
            throw new SecretDecryptionException("Encrypted secret envelope is malformed");
        }
        String keyId = rest.substring(0, sep);
        if (!KEY_ID_PATTERN.matcher(keyId).matches()) {
            throw new SecretDecryptionException("Encrypted secret contains an invalid key id");
        }
        SecretKey key = keysById.get(keyId);
        if (key == null) {
            throw new SecretDecryptionException("No decryption key configured for key id '" + keyId + "'");
        }

        byte[] payload;
        try {
            payload = URL_DECODER.decode(rest.substring(sep + 1));
        } catch (IllegalArgumentException ex) {
            throw new SecretDecryptionException("Encrypted secret payload is not valid base64url");
        }
        if (payload.length < MIN_PAYLOAD_BYTES) {
            throw new SecretDecryptionException("Encrypted secret payload is truncated");
        }

        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, payload, 0, NONCE_BYTES));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            byte[] plain = cipher.doFinal(payload, NONCE_BYTES, payload.length - NONCE_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (AEADBadTagException ex) {
            throw new SecretDecryptionException(
                    "Encrypted secret failed authentication (wrong key, tampered data, or mismatched AAD)");
        } catch (GeneralSecurityException ex) {
            throw new SecretDecryptionException("Encrypted secret decryption failed");
        }
    }

    /**
     * Decrypts {@code value} when {@link #isEncrypted(String)} is true; otherwise returns it
     * unchanged (for legacy plain-text rows not yet processed by the re-encryption job).
     */
    public String decryptIfEncrypted(String value, String aad) {
        if (value == null || !isEncrypted(value)) {
            return value;
        }
        return decrypt(value, aad);
    }

    static Map<String, byte[]> parseOldKeys(String oldKeysSpec) {
        if (oldKeysSpec == null || oldKeysSpec.isBlank()) {
            return Map.of();
        }
        Map<String, byte[]> parsed = new LinkedHashMap<>();
        String[] entries = oldKeysSpec.split(",", -1);
        for (String rawEntry : entries) {
            String entry = rawEntry.trim();
            if (entry.isEmpty()) {
                throw new IllegalStateException(
                        "SECRETS_ENCRYPTION_OLD_KEYS contains an empty entry; expected comma-separated id:base64key");
            }
            int colon = entry.indexOf(':');
            if (colon <= 0 || colon == entry.length() - 1 || entry.indexOf(':', colon + 1) != -1) {
                throw new IllegalStateException(
                        "Invalid entry in SECRETS_ENCRYPTION_OLD_KEYS; expected id:base64key");
            }
            String id = entry.substring(0, colon).trim();
            String encoded = entry.substring(colon + 1).trim();
            validateKeyId(id, "SECRETS_ENCRYPTION_OLD_KEYS key id");
            if (parsed.containsKey(id)) {
                throw new IllegalStateException(
                        "Duplicate key id '" + id + "' in SECRETS_ENCRYPTION_OLD_KEYS");
            }
            parsed.put(id, decodeBase64Key(encoded, "SECRETS_ENCRYPTION_OLD_KEYS[" + id + "]"));
        }
        return parsed;
    }

    private static byte[] decodeBase64Key(String base64, String source) {
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException(source + " must be valid base64");
        }
        validateKeyBytes(decoded, source);
        return decoded;
    }

    private static void validateKeyBytes(byte[] keyBytes, String source) {
        if (keyBytes == null || keyBytes.length != KEY_BYTES) {
            int actual = keyBytes == null ? 0 : keyBytes.length;
            throw new IllegalStateException(
                    source + " must decode to exactly " + KEY_BYTES + " bytes (got " + actual + ")");
        }
    }

    private static void validateKeyId(String keyId, String source) {
        if (keyId == null || !KEY_ID_PATTERN.matcher(keyId).matches()) {
            throw new IllegalStateException(
                    source + " must match " + KEY_ID_PATTERN.pattern());
        }
    }

    private static void requireAad(String aad) {
        if (aad == null || aad.isBlank()) {
            throw new IllegalArgumentException("aad must not be blank");
        }
    }
}
