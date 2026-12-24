package com.faultlens.api.service;

import com.faultlens.api.model.AlarmChannel;
import com.faultlens.api.notification.Notification;
import com.faultlens.api.notification.NotificationChannel;
import com.faultlens.api.notification.PersonalChannel;
import com.faultlens.api.notification.ProjectAudience;
import com.faultlens.api.notification.ProjectAudienceLoader;
import com.faultlens.api.notification.ProjectChannel;
import com.faultlens.api.notification.ProjectWarningThrottle;
import com.faultlens.api.notification.Recipient;
import io.micrometer.core.instrument.Metrics;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

/**
 * Announces a raised alarm on the requested {@link NotificationChannel channels} (P07).
 *
 * <p>{@code @Async}: these are outgoing network calls (Slack, SMTP, webhooks) that must not hold
 * up alarm processing. Project channels are sent once; personal channels go to every user who has
 * access to the project when the alarm is sent and opted in (P11 / 7). Each delivery is retried a
 * few times; one channel or recipient failing never stops the others. The personal part is bounded
 * per project (alarms in flight, concurrent sends and wait time) so one project's alarm storm cannot
 * starve others or pile up virtual threads; project channels (in-app) are outside of all bounds.
 */
@Slf4j
@Service
public class AlarmNotifier {
    /** Alarms in their personal part at once: loading the audience, waiting, sending or backing off. */
    static final int MAX_IN_FLIGHT_ALARMS_PER_PROJECT = 500;
    static final Duration DEFAULT_PERMIT_WAIT_TIMEOUT = Duration.ofSeconds(30);

    private final ProjectAudienceLoader audiences;
    private final List<ProjectChannel> projectChannels;
    private final List<PersonalChannel> personalChannels;
    private final int attempts;
    private final long backoffMs;
    private final int maxConcurrentSendsPerProject;
    private final int maxInFlightAlarmsPerProject;
    private final long permitWaitTimeoutMs;
    private final ProjectWarningThrottle unverifiedEmailWarnings;
    private final ProjectWarningThrottle droppedSendWarnings;
    private final ConcurrentHashMap<Long, ProjectLimiter> projectLimiters = new ConcurrentHashMap<>();

    @Autowired
    public AlarmNotifier(
            ProjectAudienceLoader audiences,
            List<ProjectChannel> projectChannels,
            List<PersonalChannel> personalChannels,
            @Value("${faultlens.alarms.notify-attempts:3}") int attempts,
            @Value("${faultlens.alarms.notify-backoff-ms:2000}") long backoffMs,
            @Value("${faultlens.alarms.max-concurrent-sends-per-project:20}") int maxConcurrentSendsPerProject) {
        this(audiences, projectChannels, personalChannels, attempts, backoffMs,
                maxConcurrentSendsPerProject, MAX_IN_FLIGHT_ALARMS_PER_PROJECT, DEFAULT_PERMIT_WAIT_TIMEOUT,
                new ProjectWarningThrottle(), new ProjectWarningThrottle());
    }

    AlarmNotifier(
            ProjectAudienceLoader audiences,
            List<ProjectChannel> projectChannels,
            List<PersonalChannel> personalChannels,
            int attempts,
            long backoffMs,
            int maxConcurrentSendsPerProject,
            int maxInFlightAlarmsPerProject,
            Duration permitWaitTimeout,
            ProjectWarningThrottle unverifiedEmailWarnings,
            ProjectWarningThrottle droppedSendWarnings) {
        this.audiences = audiences;
        this.projectChannels = List.copyOf(projectChannels);
        this.personalChannels = List.copyOf(personalChannels);
        this.attempts = Math.max(1, attempts);
        this.backoffMs = Math.max(0, backoffMs);
        this.maxConcurrentSendsPerProject = Math.max(1, maxConcurrentSendsPerProject);
        this.maxInFlightAlarmsPerProject = Math.max(1, maxInFlightAlarmsPerProject);
        this.permitWaitTimeoutMs = Math.max(0L, Objects.requireNonNull(permitWaitTimeout, "permitWaitTimeout").toMillis());
        this.unverifiedEmailWarnings = Objects.requireNonNull(unverifiedEmailWarnings, "unverifiedEmailWarnings");
        this.droppedSendWarnings = Objects.requireNonNull(droppedSendWarnings, "droppedSendWarnings");
    }

    /** Announces an alarm of this project on the given channels; runs on the async executor. */
    @Async
    public void notifyProject(long projectId, Notification notification, Set<AlarmChannel> requested) {
        // Project channels (in-app) only hand off locally and take no permit.
        for (ProjectChannel channel : usable(projectChannels, requested)) {
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            sendProjectChannel(channel, projectId, notification);
        }
        List<PersonalChannel> personal = usable(personalChannels, requested);
        if (personal.isEmpty()) {
            return;
        }
        ProjectLimiter limiter = limiterFor(projectId);
        if (!limiter.inFlight().tryAcquire()) {
            drop(projectId);
            return;
        }
        try {
            notifyPersonally(projectId, notification, personal, limiter);
        } finally {
            limiter.inFlight().release();
        }
    }

    private void notifyPersonally(long projectId, Notification notification, List<PersonalChannel> personal,
                                  ProjectLimiter limiter) {
        ProjectAudience audience = audienceOf(projectId);
        if (audience.unverifiedEmailCount() > 0 && hasEmailChannel(personal)
                && unverifiedEmailWarnings.shouldLog(projectId)) {
            log.warn("Skipped alarm e-mail for {} recipient(s) in project {} because their e-mail address is not verified",
                    audience.unverifiedEmailCount(), projectId);
        }
        if (audience.recipients().isEmpty()) {
            return;
        }
        Notification named = notification.inProject(audience.projectName());
        for (Recipient recipient : audience.recipients()) {
            for (PersonalChannel channel : personal) {
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                if (accepts(channel, recipient)
                        && !withRetry(projectId, limiter, channel.type() + " → " + recipient.username(), attempts,
                                () -> channel.send(named, recipient))) {
                    return;
                }
            }
        }
    }

    private void sendProjectChannel(ProjectChannel channel, long projectId, Notification notification) {
        try {
            if (!channel.send(projectId, notification)) {
                log.warn("{} alarm notification failed", channel.type());
            }
        } catch (Exception e) {
            log.warn("{} alarm notification failed", channel.type(), e);
        }
    }

    private static boolean hasEmailChannel(List<PersonalChannel> channels) {
        return channels.stream().anyMatch(channel -> channel.type() == AlarmChannel.EMAIL);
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

    private ProjectLimiter limiterFor(long projectId) {
        return projectLimiters.computeIfAbsent(projectId,
                id -> new ProjectLimiter(maxConcurrentSendsPerProject, maxInFlightAlarmsPerProject));
    }

    private AcquireResult acquirePermit(ProjectLimiter limiter) {
        try {
            return limiter.permits().tryAcquire(permitWaitTimeoutMs, TimeUnit.MILLISECONDS)
                    ? AcquireResult.ACQUIRED
                    : AcquireResult.DROPPED;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return AcquireResult.INTERRUPTED;
        }
    }

    /** The personal notifications of an alarm over a bound: counted, and logged at most hourly per project. */
    private void drop(long projectId) {
        Metrics.counter("faultlens.alarms.notifications.dropped").increment();
        if (droppedSendWarnings.shouldLog(projectId)) {
            log.warn("Dropped personal alarm notifications for project {} because outgoing sends are saturated",
                    projectId);
        }
    }

    /**
     * Tries up to {@code tries} times (send returned false or threw), backing off linearly.
     *
     * @return {@code false} when interrupted or a per-project send bound is hit, stopping the rest
     *         of this alarm's personal notifications
     */
    private boolean withRetry(long projectId, ProjectLimiter limiter, String label, int tries, BooleanSupplier send) {
        for (int attempt = 1; attempt <= tries; attempt++) {
            AcquireResult acquired = acquirePermit(limiter);
            if (acquired == AcquireResult.INTERRUPTED) {
                return false;
            }
            if (acquired == AcquireResult.DROPPED) {
                drop(projectId);
                return false;
            }
            try {
                if (send.getAsBoolean()) {
                    return true;
                }
                log.warn("{} alarm notification failed (attempt {}/{})", label, attempt, tries);
            } catch (Exception e) {
                log.warn("{} alarm notification failed (attempt {}/{})", label, attempt, tries, e);
            } finally {
                limiter.permits().release();
            }
            if (Thread.currentThread().isInterrupted()) {
                return false;
            }
            if (attempt < tries && backoffMs > 0) {
                try {
                    Thread.sleep(backoffMs * attempt);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        log.error("{} alarm notification gave up after {} attempts", label, tries);
        return true;
    }

    private enum AcquireResult {
        ACQUIRED,
        DROPPED,
        INTERRUPTED
    }

    private record ProjectLimiter(Semaphore permits, Semaphore inFlight) {
        ProjectLimiter(int maxConcurrent, int maxInFlight) {
            this(new Semaphore(maxConcurrent, true), new Semaphore(maxInFlight, false));
        }
    }
}
