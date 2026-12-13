package com.faultlens.api.service;

import com.faultlens.api.model.AlarmChannel;
import com.faultlens.api.notification.Notification;
import com.faultlens.api.notification.NotificationChannel;
import com.faultlens.api.notification.PersonalChannel;
import com.faultlens.api.notification.ProjectAudience;
import com.faultlens.api.notification.ProjectAudienceLoader;
import com.faultlens.api.notification.ProjectChannel;
import com.faultlens.api.notification.Recipient;
import io.micrometer.core.instrument.Metrics;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

/**
 * Announces a raised alarm on the requested {@link NotificationChannel channels} (P07).
 *
 * <p>{@code @Async}: these are outgoing network calls (Slack, SMTP, webhooks) that must not hold
 * up alarm processing. Project channels are sent once; personal channels go to every user who has
 * access to the project when the alarm is sent and opted in (P11 / 7). Each delivery is retried a
 * few times; one channel or recipient failing never stops the others.
 */
@Slf4j
@Service
public class AlarmNotifier {
    private final ProjectAudienceLoader audiences;
    private final List<ProjectChannel> projectChannels;
    private final List<PersonalChannel> personalChannels;
    private final int attempts;
    private final long backoffMs;

    public AlarmNotifier(
            ProjectAudienceLoader audiences,
            List<ProjectChannel> projectChannels,
            List<PersonalChannel> personalChannels,
            @Value("${faultlens.alarms.notify-attempts:3}") int attempts,
            @Value("${faultlens.alarms.notify-backoff-ms:2000}") long backoffMs) {
        this.audiences = audiences;
        this.projectChannels = List.copyOf(projectChannels);
        this.personalChannels = List.copyOf(personalChannels);
        this.attempts = Math.max(1, attempts);
        this.backoffMs = Math.max(0, backoffMs);
    }

    /** Announces an alarm of this project on the given channels; runs on the async executor. */
    @Async
    public void notifyProject(long projectId, Notification notification, Set<AlarmChannel> requested) {
        for (ProjectChannel channel : usable(projectChannels, requested)) {
            withRetry(channel.type().name(), 1, () -> channel.send(projectId, notification));
        }
        List<PersonalChannel> personal = usable(personalChannels, requested);
        if (personal.isEmpty()) {
            return;
        }
        ProjectAudience audience = audienceOf(projectId);
        if (audience.recipients().isEmpty()) {
            return;
        }
        Notification named = notification.inProject(audience.projectName());
        for (Recipient recipient : audience.recipients()) {
            for (PersonalChannel channel : personal) {
                if (accepts(channel, recipient)) {
                    withRetry(channel.type() + " → " + recipient.username(), attempts,
                            () -> channel.send(named, recipient));
                }
            }
        }
    }

    private <C extends NotificationChannel> List<C> usable(List<C> channels, Set<AlarmChannel> requested) {
        return channels.stream()
                .filter(channel -> requested.contains(channel.type()))
                .filter(this::available)
                .toList();
    }

    private boolean available(NotificationChannel channel) {
        try {
            return channel.isAvailable();
        } catch (Exception e) {
            log.error("{} availability check failed", channel.type(), e);
            return false;
        }
    }

    private static boolean accepts(PersonalChannel channel, Recipient recipient) {
        try {
            return channel.accepts(recipient);
        } catch (Exception e) {
            log.error("{} could not evaluate recipient {}", channel.type(), recipient.username(), e);
            return false;
        }
    }

    /**
     * Without an answer who has access, nobody is told personally: a missed message is in the alarm
     * list, one sent to a stranger cannot be taken back. {@code faultlens_alarms_audience_failures_total}
     * shows that it happened.
     */
    private ProjectAudience audienceOf(long projectId) {
        try {
            return audiences.load(projectId);
        } catch (Exception e) {
            log.error("Could not load who has access to project {}; nobody is notified personally", projectId, e);
            Metrics.counter("faultlens.alarms.audience.failures").increment();
            return new ProjectAudience(null, List.of());
        }
    }

    /** Tries up to {@code tries} times (send returned false or threw), backing off linearly. */
    private void withRetry(String label, int tries, BooleanSupplier send) {
        for (int attempt = 1; attempt <= tries; attempt++) {
            try {
                if (send.getAsBoolean()) {
                    return;
                }
                log.warn("{} alarm notification failed (attempt {}/{})", label, attempt, tries);
            } catch (Exception e) {
                log.warn("{} alarm notification failed (attempt {}/{})", label, attempt, tries, e);
            }
            if (attempt < tries && backoffMs > 0) {
                try {
                    Thread.sleep(backoffMs * attempt);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
        log.error("{} alarm notification gave up after {} attempts", label, tries);
    }
}
