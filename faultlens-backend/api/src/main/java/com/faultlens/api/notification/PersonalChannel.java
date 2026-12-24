package com.faultlens.api.notification;

/**
 * Reaches single users at an address of their own, wherever it points to. The channel cannot know
 * who may see the alarm: the notifier only hands it users with access to the alarm's project.
 *
 * <p>{@link #send} returns {@code false} (or throws) on failure; the notifier retries a few times.
 * A channel must not let one recipient's failure affect the others.
 */
public interface PersonalChannel extends NotificationChannel {
    /** Whether this recipient opted in and has an address for this channel. */
    boolean accepts(Recipient recipient);

    boolean send(Notification notification, Recipient recipient);
}
