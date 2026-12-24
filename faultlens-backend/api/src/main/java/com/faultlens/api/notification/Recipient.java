package com.faultlens.api.notification;

import com.faultlens.api.model.NotificationSettings;

/**
 * A user as seen by the notification channels: their address book entry plus opt-ins.
 *
 * @param locale the language to write to them: their own choice, else the installation's
 */
public record Recipient(String username, String email, String locale, NotificationSettings settings) {
}
