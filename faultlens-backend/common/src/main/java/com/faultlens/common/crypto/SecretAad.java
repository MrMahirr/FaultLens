package com.faultlens.common.crypto;

/**
 * Single definition of the AES-GCM Additional Authenticated Data (AAD) context strings bound to
 * each encrypted secret. Binding the owning project/user and field path ensures a ciphertext copied
 * into another project's, user's, or field's column fails authentication on decryption.
 *
 * <p>JSON field paths for {@code log_sources.config} use dotted keys and bracketed array indices:
 * <ul>
 *   <li>top-level key: {@code password} → {@code log_source:<projectId>:password}</li>
 *   <li>nested object key: {@code auth.token} → {@code log_source:<projectId>:auth.token}</li>
 *   <li>object inside array: {@code hosts[0].password} → {@code log_source:<projectId>:hosts[0].password}</li>
 *   <li>direct scalar element in secret array: {@code tokens[0]} → {@code log_source:<projectId>:tokens[0]}</li>
 * </ul>
 *
 * <p>Known limit: {@code log_sources} AAD binds {@code projectId} and {@code fieldPath} (not
 * {@code source_id} or {@code host}), so moving a ciphertext between two sources in the same
 * project at the same JSON path with direct DB write access is not detected by AAD alone.
 */
public final class SecretAad {
    private SecretAad() {
    }

    /** Context for a secret JSON path inside {@code log_sources.config}. */
    public static String logSource(long projectId, String fieldPath) {
        if (fieldPath == null || fieldPath.isBlank()) {
            throw new IllegalArgumentException("Log source secret fieldPath must not be blank");
        }
        return "log_source:" + projectId + ":" + fieldPath;
    }

    /** Context for a secret column of {@code notification_settings}. */
    public static String notificationSettings(long userId, String column) {
        if (column == null || column.isBlank()) {
            throw new IllegalArgumentException("Notification settings column must not be blank");
        }
        return "notification_settings:" + userId + ":" + column;
    }
}
