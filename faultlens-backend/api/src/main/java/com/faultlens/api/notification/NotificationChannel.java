package com.faultlens.api.notification;

import com.faultlens.api.model.AlarmChannel;

/**
 * A way to announce alarms (P07). {@link com.faultlens.api.service.AlarmNotifier} picks the
 * channels an alarm rule asked for and fans out:
 *
 * <ul>
 *   <li>a {@link ProjectChannel} (in-app) is sent once, to the alarm's project;</li>
 *   <li>a {@link PersonalChannel} (Slack, e-mail, webhook) is sent to every recipient it accepts,
 *       i.e. users with access to the project who opted in and configured an address.</li>
 * </ul>
 */
public interface NotificationChannel {
    AlarmChannel type();

    /** Whether the server is set up for this channel at all (e.g. SMTP configured). */
    default boolean isAvailable() {
        return true;
    }
}
