package com.faultlens.api.notification;

import com.faultlens.common.crypto.SecretAad;
import com.faultlens.common.crypto.SecretCipher;
import com.faultlens.common.crypto.SecretDecryptionException;

/**
 * Encryption, decryption and key-rotation helpers for the secret columns of
 * {@code notification_settings} ({@value #COLUMN_SLACK_WEBHOOK} and {@value #COLUMN_WEBHOOK_URL}),
 * bound to {@code user_id} via {@link SecretAad#notificationSettings(long, String)}.
 */
public final class NotificationSettingsSecrets {
    public static final String COLUMN_SLACK_WEBHOOK = "slack_webhook";
    public static final String COLUMN_WEBHOOK_URL = "webhook_url";

    private NotificationSettingsSecrets() {
    }

    public record DecryptOutcome(String value, boolean unreadable, String errorMessage) {
    }

    public record ReencryptOutcome(String value, boolean changed, boolean unreadable, String errorMessage) {
        static ReencryptOutcome unchanged(String value) {
            return new ReencryptOutcome(value, false, false, null);
        }

        static ReencryptOutcome updated(String value) {
            return new ReencryptOutcome(value, true, false, null);
        }

        static ReencryptOutcome unreadable(String originalValue, String errorMessage) {
            return new ReencryptOutcome(originalValue, false, true, errorMessage);
        }
    }

    /** Encrypts a non-blank webhook secret for storage; leaves {@code null} and blank values as-is. */
    public static String encrypt(String value, Long userId, String column, SecretCipher cipher) {
        if (value == null || value.isBlank()) {
            return value;
        }
        if (userId == null) {
            throw new IllegalStateException("Cannot encrypt notification secret without userId");
        }
        return cipher.encrypt(value, SecretAad.notificationSettings(userId, column));
    }

    /**
     * Decrypts a stored webhook secret when encrypted; passes legacy plain text through unchanged.
     * Never throws on decryption failure — callers check {@link DecryptOutcome#unreadable()}.
     */
    public static DecryptOutcome decrypt(String value, Long userId, String column, SecretCipher cipher) {
        if (value == null || value.isBlank()) {
            return new DecryptOutcome(value, false, null);
        }
        if (!SecretCipher.isEncrypted(value)) {
            return new DecryptOutcome(value, false, null);
        }
        if (userId == null) {
            return new DecryptOutcome(null, true, "missing userId for decryption context");
        }
        try {
            String plain = cipher.decrypt(value, SecretAad.notificationSettings(userId, column));
            return new DecryptOutcome(plain, false, null);
        } catch (SecretDecryptionException ex) {
            return new DecryptOutcome(null, true, ex.getMessage());
        }
    }

    /**
     * Re-encrypts a stored webhook secret when it is plain text or encrypted with a non-current key
     * id; returns unchanged when blank or already encrypted with {@link SecretCipher#currentKeyId()}.
     */
    public static ReencryptOutcome reencrypt(String value, long userId, String column, SecretCipher cipher) {
        if (value == null || value.isBlank()) {
            return ReencryptOutcome.unchanged(value);
        }
        if (cipher.isEncryptedWithCurrentKey(value)) {
            return ReencryptOutcome.unchanged(value);
        }
        String aad = SecretAad.notificationSettings(userId, column);
        try {
            String plain = SecretCipher.isEncrypted(value) ? cipher.decrypt(value, aad) : value;
            return ReencryptOutcome.updated(cipher.encrypt(plain, aad));
        } catch (SecretDecryptionException ex) {
            return ReencryptOutcome.unreadable(value, ex.getMessage());
        }
    }
}
