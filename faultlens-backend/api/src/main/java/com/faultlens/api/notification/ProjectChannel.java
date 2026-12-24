package com.faultlens.api.notification;

/** Announces an alarm once, to a project as a whole. Local to the server, so it is not retried. */
public interface ProjectChannel extends NotificationChannel {
    boolean send(long projectId, Notification notification);
}
