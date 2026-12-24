package com.faultlens.api.service;

import static org.mockito.ArgumentMatchers.argThat;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.faultlens.common.text.LocalizedText;
import com.faultlens.api.model.AlarmChannel;
import com.faultlens.api.model.NotificationSettings;
import com.faultlens.api.notification.EmailChannel;
import com.faultlens.api.notification.InAppChannel;
import com.faultlens.api.notification.Notification;
import com.faultlens.api.notification.ProjectAudience;
import com.faultlens.api.notification.ProjectAudienceLoader;
import com.faultlens.api.notification.ProjectWarningThrottle;
import com.faultlens.api.notification.Recipient;
import com.faultlens.api.notification.SlackChannel;
import com.faultlens.api.notification.WebhookChannel;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;

class AlarmNotifierTest {
    private static final LocalizedText TITLE =
            new LocalizedText("Yeni Kritik Hata Tespit Edildi!", "New Critical Error Detected!");
    private static final LocalizedText MESSAGE =
            new LocalizedText("Hata Analizi (Grup ID: 42)", "Error analysis (Group ID: 42)");

    private ProjectAudienceLoader audiences;
    private SlackNotificationService slack;
    private InAppNotificationService inApp;
    private EmailChannel email;
    private WebhookChannel webhook;
    private AlarmNotifier notifier;

    @BeforeEach
    void setUp() {
        audiences = mock(ProjectAudienceLoader.class);
        slack = mock(SlackNotificationService.class);
        inApp = mock(InAppNotificationService.class);
        email = mock(EmailChannel.class);
        webhook = mock(WebhookChannel.class);
        when(email.type()).thenReturn(AlarmChannel.EMAIL);
        when(email.isAvailable()).thenReturn(true);
        when(email.accepts(any())).thenAnswer(inv -> {
            Recipient r = inv.getArgument(0);
            return r.settings().isEmailEnabled() && r.email() != null;
        });
        when(email.send(any(), any())).thenReturn(true);
        when(webhook.type()).thenReturn(AlarmChannel.WEBHOOK);
        when(webhook.isAvailable()).thenReturn(true);
        audience();
        when(slack.sendNotification(anyString(), anyString())).thenReturn(true);
        // Real Slack/in-app channels over mocked transports; 3 attempts, no sleeping in tests.
        notifier = new AlarmNotifier(audiences, List.of(new InAppChannel(inApp)),
                List.of(new SlackChannel(slack), email, webhook), 3, 0, 20);
    }

    /** Who has access to project 7. */
    private void audience(Recipient... recipients) {
        when(audiences.load(7L)).thenReturn(new ProjectAudience("Acme / Shop", List.of(recipients)));
    }

    /** An analysis alarm: every channel. */
    private void notifyProject() {
        notifier.notifyProject(7L, Notification.of(TITLE, MESSAGE), EnumSet.allOf(AlarmChannel.class));
    }

    @Test
    void alwaysBroadcastsInApp() {
        notifyProject();

        verify(inApp).broadcastAlarm(eq(7L), eq(TITLE), argThat(message -> message.tr().contains("Grup ID: 42")));
    }

    @Test
    void notifiesOnlyTheChannelsEachUserEnabled() {
        audience(
                recipient(1L, null, true, "https://hooks.slack.com/a", false),
                recipient(2L, "ops@example.com", false, "https://hooks.slack.com/b", true),
                recipient(3L, null, true, null, true));

        notifyProject();

        verify(slack).sendNotification(eq("https://hooks.slack.com/a"), contains("Grup ID: 42"));
        verify(slack, never()).sendNotification(eq("https://hooks.slack.com/b"), anyString());
        ArgumentCaptor<Recipient> to = ArgumentCaptor.forClass(Recipient.class);
        verify(email).send(any(Notification.class), to.capture());
        // user 3: e-mail on but no address; slack on but no webhook → nothing
        assertThat(to.getAllValues()).extracting(Recipient::email).containsExactly("ops@example.com");
    }

    @Test
    void ruleAlarmsUseOnlyTheRulesChannelsAndCarryTheSeverity() {
        audience(recipient(2L, "ops@example.com", true, "https://hooks.slack.com/b", true));

        notifier.notifyProject(7L, new Notification(new LocalizedText("Alarm: x", "Alarm: x"), MESSAGE, "ERROR", Instant.now()),
                EnumSet.of(AlarmChannel.EMAIL));

        verify(inApp, never()).broadcastAlarm(anyLong(), any(), any());
        verify(slack, never()).sendNotification(anyString(), anyString());
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(email).send(sent.capture(), any());
        assertThat(sent.getValue().severity()).isEqualTo("ERROR");
    }

    @Test
    void skipsChannelsTheServerIsNotSetUpFor() {
        when(email.isAvailable()).thenReturn(false);
        audience(recipient(2L, "ops@example.com", false, null, true));

        notifyProject();

        verify(email, never()).send(any(), any());
    }

    @Test
    void aFailingChannelDoesNotStopTheOthers() {
        doThrow(new RuntimeException("ws down")).when(inApp).broadcastAlarm(anyLong(), any(), any());
        when(slack.sendNotification(eq("https://hooks.slack.com/a"), anyString())).thenThrow(new RuntimeException("slack down"));
        audience(
                recipient(1L, "a@example.com", true, "https://hooks.slack.com/a", true),
                recipient(2L, null, true, "https://hooks.slack.com/b", false));

        notifyProject();

        verify(email).send(any(), any());
        verify(slack).sendNotification(eq("https://hooks.slack.com/b"), anyString());
    }

    @Test
    void retriesAFailedSendAndStopsOnSuccess() {
        audience(recipient(1L, null, true, "https://hooks.slack.com/a", false));
        when(slack.sendNotification(anyString(), anyString())).thenReturn(false, true);

        notifyProject();

        verify(slack, times(2)).sendNotification(eq("https://hooks.slack.com/a"), anyString());
    }

    @Test
    void givesUpAfterTheConfiguredAttempts() {
        audience(recipient(1L, null, true, "https://hooks.slack.com/a", false));
        when(slack.sendNotification(anyString(), anyString())).thenThrow(new RuntimeException("down"));

        notifyProject();

        verify(slack, times(3)).sendNotification(eq("https://hooks.slack.com/a"), anyString());
    }

    @Test
    void whoeverIsToldPersonallyReadsWhichProjectItIsAbout() {
        audience(recipient(1L, null, true, "https://hooks.slack.com/a", false));

        notifyProject();

        verify(slack).sendNotification("https://hooks.slack.com/a", TITLE.tr() + "\nProje: Acme / Shop\n" + MESSAGE.tr());
    }

    @Test
    void withoutAnAnswerWhoHasAccessNobodyIsToldPersonally() {
        when(audiences.load(7L)).thenThrow(new RuntimeException("database down"));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Metrics.addRegistry(registry);
        try {
            notifyProject();

            verify(inApp).broadcastAlarm(eq(7L), eq(TITLE), any());
            verify(slack, never()).sendNotification(anyString(), anyString());
            verify(email, never()).send(any(), any());
            verify(webhook, never()).send(any(), any());
            assertThat(registry.counter("faultlens.alarms.audience.failures").count()).isEqualTo(1);
        } finally {
            Metrics.removeRegistry(registry);
        }
    }

    @Test
    void limitsConcurrentSendsPerProjectWithoutBlockingOtherProjects() throws Exception {
        AlarmNotifier limited = new AlarmNotifier(audiences, List.of(), List.of(new SlackChannel(slack)), 1, 0, 2);
        when(audiences.load(7L)).thenReturn(new ProjectAudience("Acme / Shop",
                List.of(recipient(1L, null, true, "https://hooks.slack.com/p7", false))));
        when(audiences.load(8L)).thenReturn(new ProjectAudience("Acme / Billing",
                List.of(recipient(2L, null, true, "https://hooks.slack.com/p8", false))));

        AtomicInteger p7Calls = new AtomicInteger();
        CountDownLatch twoInFlight = new CountDownLatch(2);
        CountDownLatch releaseFirstTwo = new CountDownLatch(1);
        CountDownLatch thirdEntered = new CountDownLatch(1);

        when(slack.sendNotification(eq("https://hooks.slack.com/p7"), anyString())).thenAnswer(inv -> {
            int call = p7Calls.incrementAndGet();
            if (call <= 2) {
                twoInFlight.countDown();
                releaseFirstTwo.await(5, TimeUnit.SECONDS);
            } else {
                thirdEntered.countDown();
            }
            return true;
        });
        when(slack.sendNotification(eq("https://hooks.slack.com/p8"), anyString())).thenReturn(true);

        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            Notification alarm = Notification.of(TITLE, MESSAGE);
            Future<?> first = pool.submit(() -> limited.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.SLACK)));
            Future<?> second = pool.submit(() -> limited.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.SLACK)));
            assertThat(twoInFlight.await(5, TimeUnit.SECONDS)).isTrue();

            Future<?> third = pool.submit(() -> limited.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.SLACK)));
            assertThat(thirdEntered.await(150, TimeUnit.MILLISECONDS)).isFalse();

            // Another project's send is not blocked by project 7's full permits.
            limited.notifyProject(8L, alarm, EnumSet.of(AlarmChannel.SLACK));
            verify(slack).sendNotification(eq("https://hooks.slack.com/p8"), anyString());

            releaseFirstTwo.countDown();
            assertThat(thirdEntered.await(5, TimeUnit.SECONDS)).isTrue();
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
            third.get(5, TimeUnit.SECONDS);
        } finally {
            releaseFirstTwo.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void releasesProjectPermitDuringBackoffAndAfterException() throws Exception {
        when(webhook.accepts(any())).thenReturn(true);
        audience(recipient(1L, null, true, "https://hooks.slack.com/p7", false));

        List<String> events = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch firstAttemptStarted = new CountDownLatch(1);
        AtomicInteger slackCalls = new AtomicInteger();
        when(slack.sendNotification(eq("https://hooks.slack.com/p7"), anyString())).thenAnswer(inv -> {
            int attempt = slackCalls.incrementAndGet();
            events.add("slack-" + attempt);
            if (attempt == 1) {
                firstAttemptStarted.countDown();
                return false;
            }
            return true;
        });
        when(webhook.send(any(), any())).thenAnswer(inv -> {
            events.add("webhook");
            return true;
        });

        AlarmNotifier withBackoff = new AlarmNotifier(
                audiences, List.of(), List.of(new SlackChannel(slack), webhook), 2, 400, 1);
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            Notification alarm = Notification.of(TITLE, MESSAGE);
            Future<?> retrying = pool.submit(() -> withBackoff.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.SLACK)));
            assertThat(firstAttemptStarted.await(5, TimeUnit.SECONDS)).isTrue();

            // Runs on the same single-permit project while the Slack retry is sleeping in back-off.
            withBackoff.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.WEBHOOK));
            retrying.get(5, TimeUnit.SECONDS);

            assertThat(events).containsExactly("slack-1", "webhook", "slack-2");
        } finally {
            pool.shutdownNow();
        }

        // An exception in send must also release the permit so subsequent sends are not stuck.
        WebhookChannel flaky = mock(WebhookChannel.class);
        when(flaky.type()).thenReturn(AlarmChannel.WEBHOOK);
        when(flaky.isAvailable()).thenReturn(true);
        when(flaky.accepts(any())).thenReturn(true);
        when(flaky.send(any(), any())).thenThrow(new RuntimeException("boom")).thenReturn(true);
        AlarmNotifier singlePermit = new AlarmNotifier(audiences, List.of(), List.of(flaky), 1, 0, 1);

        singlePermit.notifyProject(7L, Notification.of(TITLE, MESSAGE), EnumSet.of(AlarmChannel.WEBHOOK));
        singlePermit.notifyProject(7L, Notification.of(TITLE, MESSAGE), EnumSet.of(AlarmChannel.WEBHOOK));
        verify(flaky, times(2)).send(any(), any());
    }

    @Test
    void logsThrottledUnverifiedEmailWarnOnlyWhenEmailChannelIsUsableAndNeverLogsAddresses() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-23T10:00:00Z"));
        Clock clock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        AlarmNotifier throttled = new AlarmNotifier(audiences, List.of(),
                List.of(new SlackChannel(slack), email), 1, 0, 20,
                AlarmNotifier.MAX_IN_FLIGHT_ALARMS_PER_PROJECT, AlarmNotifier.DEFAULT_PERMIT_WAIT_TIMEOUT,
                new ProjectWarningThrottle(clock), new ProjectWarningThrottle(clock));

        when(audiences.load(7L)).thenReturn(new ProjectAudience("Acme / Shop",
                List.of(recipient(1L, null, true, "https://hooks.slack.com/a", true)), 1L));
        when(audiences.load(8L)).thenReturn(new ProjectAudience("Acme / Billing",
                List.of(recipient(2L, null, true, "https://hooks.slack.com/b", true)), 2L));

        Logger logger = (Logger) LoggerFactory.getLogger(AlarmNotifier.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            Notification alarm = Notification.of(TITLE, MESSAGE);

            // Slack-only rule -> no e-mail would be sent, so no warning.
            throttled.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.SLACK));
            // EMAIL requested, but SMTP not configured -> no warning.
            when(email.isAvailable()).thenReturn(false);
            throttled.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.EMAIL, AlarmChannel.SLACK));
            assertThat(appender.list.stream().filter(e -> e.getLevel() == Level.WARN)).isEmpty();

            // SMTP available and EMAIL requested -> warn at most once per project and hour.
            when(email.isAvailable()).thenReturn(true);
            throttled.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.EMAIL, AlarmChannel.SLACK));
            throttled.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.EMAIL));
            now.set(now.get().plus(Duration.ofMinutes(30)));
            throttled.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.EMAIL));
            throttled.notifyProject(8L, alarm, EnumSet.of(AlarmChannel.EMAIL));
            now.set(now.get().plus(Duration.ofMinutes(31)));
            throttled.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.EMAIL));

            List<ILoggingEvent> warns = appender.list.stream()
                    .filter(event -> event.getLevel() == Level.WARN)
                    .toList();
            assertThat(warns).hasSize(3);
            assertThat(warns.get(0).getFormattedMessage())
                    .contains("1 recipient(s)")
                    .contains("project 7")
                    .doesNotContain("@");
            assertThat(warns.get(1).getFormattedMessage())
                    .contains("2 recipient(s)")
                    .contains("project 8")
                    .doesNotContain("@");
            assertThat(warns.get(2).getFormattedMessage())
                    .contains("1 recipient(s)")
                    .contains("project 7")
                    .doesNotContain("@");
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void deliversInAppImmediatelyEvenWhenProjectPermitsAreAllTaken() throws Exception {
        AlarmNotifier limited = new AlarmNotifier(
                audiences, List.of(new InAppChannel(inApp)), List.of(new SlackChannel(slack)),
                1, 0, 1, 2, Duration.ofSeconds(5),
                new ProjectWarningThrottle(), new ProjectWarningThrottle());
        audience(recipient(1L, null, true, "https://hooks.slack.com/p7", false));

        CountDownLatch permitTaken = new CountDownLatch(1);
        CountDownLatch releasePermit = new CountDownLatch(1);
        CountDownLatch secondInAppDelivered = new CountDownLatch(1);
        AtomicInteger slackCalls = new AtomicInteger();

        when(slack.sendNotification(eq("https://hooks.slack.com/p7"), anyString())).thenAnswer(inv -> {
            if (slackCalls.incrementAndGet() == 1) {
                permitTaken.countDown();
                releasePermit.await(5, TimeUnit.SECONDS);
            }
            return true;
        });
        doAnswer(inv -> {
            if ("Second".equals(inv.getArgument(1, LocalizedText.class).tr())) {
                secondInAppDelivered.countDown();
            }
            return null;
        }).when(inApp).broadcastAlarm(eq(7L), any(), any());

        Thread blocker = Thread.startVirtualThread(() ->
                limited.notifyProject(7L, Notification.of(TITLE, MESSAGE), EnumSet.of(AlarmChannel.SLACK)));
        Thread mixed = null;
        try {
            assertThat(permitTaken.await(5, TimeUnit.SECONDS)).isTrue();

            // In-app-only alarm returns immediately without needing a permit.
            limited.notifyProject(7L, Notification.of(TITLE, MESSAGE), EnumSet.of(AlarmChannel.IN_APP));
            verify(inApp).broadcastAlarm(eq(7L), eq(TITLE), any());

            // Mixed alarm delivers in-app right away while its personal channel waits for a permit.
            mixed = Thread.startVirtualThread(() -> limited.notifyProject(7L,
                    Notification.of(new LocalizedText("Second", "Second"), MESSAGE),
                    EnumSet.of(AlarmChannel.IN_APP, AlarmChannel.SLACK)));
            assertThat(secondInAppDelivered.await(5, TimeUnit.SECONDS)).isTrue();

            releasePermit.countDown();
            assertThat(blocker.join(Duration.ofSeconds(5))).isTrue();
            assertThat(mixed.join(Duration.ofSeconds(5))).isTrue();
            assertThat(slackCalls.get()).isEqualTo(2);
        } finally {
            releasePermit.countDown();
            blocker.join(Duration.ofSeconds(5));
            if (mixed != null) {
                mixed.join(Duration.ofSeconds(5));
            }
        }
    }

    @Test
    void dropsPersonalNotificationsImmediatelyWhenInFlightBoundIsFullWithoutAffectingOtherProjects() throws Exception {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-23T10:00:00Z"));
        Clock clock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        AlarmNotifier limited = new AlarmNotifier(
                audiences, List.of(), List.of(new SlackChannel(slack), email),
                1, 0, 1, 2, Duration.ofSeconds(5),
                new ProjectWarningThrottle(clock), new ProjectWarningThrottle(clock));

        when(audiences.load(7L)).thenReturn(new ProjectAudience("Acme / Shop",
                List.of(recipient(1L, "ops@example.com", true, "https://hooks.slack.com/p7", true))));
        when(audiences.load(8L)).thenReturn(new ProjectAudience("Acme / Billing",
                List.of(recipient(2L, null, true, "https://hooks.slack.com/p8", false))));

        CountDownLatch firstInFlight = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch waiterDelivered = new CountDownLatch(1);
        AtomicInteger p7Calls = new AtomicInteger();

        when(slack.sendNotification(eq("https://hooks.slack.com/p7"), anyString())).thenAnswer(inv -> {
            if (p7Calls.incrementAndGet() == 1) {
                firstInFlight.countDown();
                releaseFirst.await(5, TimeUnit.SECONDS);
            } else {
                waiterDelivered.countDown();
            }
            return true;
        });
        when(slack.sendNotification(eq("https://hooks.slack.com/p8"), anyString())).thenReturn(true);

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Metrics.addRegistry(registry);
        Logger logger = (Logger) LoggerFactory.getLogger(AlarmNotifier.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        Notification alarm = Notification.of(TITLE, MESSAGE);
        Thread inFlight = Thread.startVirtualThread(
                () -> limited.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.SLACK)));
        Thread waiter = null;
        try {
            assertThat(firstInFlight.await(5, TimeUnit.SECONDS)).isTrue();

            waiter = Thread.startVirtualThread(
                    () -> limited.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.SLACK)));
            awaitTimedWaiting(waiter);

            // In-flight bound (2) is full: returns immediately without loading the audience, and counts once.
            limited.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.SLACK, AlarmChannel.EMAIL));
            verify(email, never()).send(any(), any());
            verify(audiences, times(2)).load(7L);
            assertThat(registry.counter("faultlens.alarms.notifications.dropped").count()).isEqualTo(1.0);

            // Second drop within the same hour increments the counter but does not emit another WARN.
            limited.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.SLACK));
            assertThat(registry.counter("faultlens.alarms.notifications.dropped").count()).isEqualTo(2.0);
            List<ILoggingEvent> warnsBeforeHour = appender.list.stream()
                    .filter(e -> e.getLevel() == Level.WARN)
                    .toList();
            assertThat(warnsBeforeHour).hasSize(1);
            assertThat(warnsBeforeHour.getFirst().getFormattedMessage()).contains("project 7");

            // After one hour another drop emits a fresh WARN.
            now.set(now.get().plus(Duration.ofMinutes(61)));
            limited.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.SLACK));
            assertThat(registry.counter("faultlens.alarms.notifications.dropped").count()).isEqualTo(3.0);
            assertThat(appender.list.stream().filter(e -> e.getLevel() == Level.WARN)).hasSize(2);

            // Another project is unaffected while project 7 is completely saturated.
            limited.notifyProject(8L, alarm, EnumSet.of(AlarmChannel.SLACK));
            verify(slack).sendNotification(eq("https://hooks.slack.com/p8"), anyString());

            releaseFirst.countDown();
            assertThat(waiterDelivered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(inFlight.join(Duration.ofSeconds(5))).isTrue();
            assertThat(waiter.join(Duration.ofSeconds(5))).isTrue();
        } finally {
            releaseFirst.countDown();
            inFlight.join(Duration.ofSeconds(5));
            if (waiter != null) {
                waiter.join(Duration.ofSeconds(5));
            }
            logger.detachAppender(appender);
            Metrics.removeRegistry(registry);
        }
    }

    @Test
    void givesUpAfterWaitTimeoutAndFreesItsPlaceInFlight() throws Exception {
        AlarmNotifier limited = new AlarmNotifier(
                audiences, List.of(), List.of(new SlackChannel(slack), email),
                1, 0, 1, 2, Duration.ofMillis(200),
                new ProjectWarningThrottle(), new ProjectWarningThrottle());
        audience(recipient(1L, "ops@example.com", true, "https://hooks.slack.com/p7", true));

        CountDownLatch firstInFlight = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch thirdDelivered = new CountDownLatch(1);
        AtomicInteger p7Calls = new AtomicInteger();

        when(slack.sendNotification(eq("https://hooks.slack.com/p7"), anyString())).thenAnswer(inv -> {
            if (p7Calls.incrementAndGet() == 1) {
                firstInFlight.countDown();
                releaseFirst.await(5, TimeUnit.SECONDS);
            } else {
                thirdDelivered.countDown();
            }
            return true;
        });

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Metrics.addRegistry(registry);
        Notification alarm = Notification.of(TITLE, MESSAGE);
        Thread inFlight = Thread.startVirtualThread(
                () -> limited.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.SLACK)));
        Thread third = null;
        try {
            assertThat(firstInFlight.await(5, TimeUnit.SECONDS)).isTrue();

            // Waits for the 200 ms limit, gives up without calling email, and releases its place in flight.
            limited.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.SLACK, AlarmChannel.EMAIL));
            verify(email, never()).send(any(), any());
            assertThat(registry.counter("faultlens.alarms.notifications.dropped").count()).isEqualTo(1.0);

            // While the first send still holds the permit, a new waiter can take the freed place.
            third = Thread.startVirtualThread(
                    () -> limited.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.SLACK)));
            awaitTimedWaiting(third);

            releaseFirst.countDown();
            assertThat(thirdDelivered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(third.join(Duration.ofSeconds(5))).isTrue();
            assertThat(inFlight.join(Duration.ofSeconds(5))).isTrue();
            assertThat(registry.counter("faultlens.alarms.notifications.dropped").count()).isEqualTo(1.0);
        } finally {
            releaseFirst.countDown();
            inFlight.join(Duration.ofSeconds(5));
            if (third != null) {
                third.join(Duration.ofSeconds(5));
            }
            Metrics.removeRegistry(registry);
        }
    }

    @Test
    void anAlarmSleepingInBackOffIsInFlightAndInterruptionReleasesIt() throws Exception {
        AlarmNotifier limited = new AlarmNotifier(
                audiences, List.of(new InAppChannel(inApp)), List.of(new SlackChannel(slack)),
                2, 30_000, 20, 1, Duration.ofSeconds(5),
                new ProjectWarningThrottle(), new ProjectWarningThrottle());
        audience(recipient(1L, null, true, "https://hooks.slack.com/p7", false));
        CountDownLatch firstAttempt = new CountDownLatch(1);
        when(slack.sendNotification(anyString(), anyString())).thenAnswer(inv -> {
            firstAttempt.countDown();
            return false;
        }).thenReturn(true);

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Metrics.addRegistry(registry);
        Notification alarm = Notification.of(TITLE, MESSAGE);
        Thread sleeping = Thread.startVirtualThread(
                () -> limited.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.SLACK)));
        try {
            assertThat(firstAttempt.await(5, TimeUnit.SECONDS)).isTrue();
            awaitTimedWaiting(sleeping);

            // No send permit is held, yet the alarm is dropped before its audience is loaded.
            limited.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.IN_APP, AlarmChannel.SLACK));
            verify(inApp).broadcastAlarm(eq(7L), eq(TITLE), any());
            verify(audiences, times(1)).load(7L);
            assertThat(registry.counter("faultlens.alarms.notifications.dropped").count()).isEqualTo(1.0);

            sleeping.interrupt();
            assertThat(sleeping.join(Duration.ofSeconds(5))).isTrue();

            limited.notifyProject(7L, alarm, EnumSet.of(AlarmChannel.SLACK));
            verify(audiences, times(2)).load(7L);
            assertThat(registry.counter("faultlens.alarms.notifications.dropped").count()).isEqualTo(1.0);
        } finally {
            sleeping.interrupt();
            sleeping.join(Duration.ofSeconds(5));
            Metrics.removeRegistry(registry);
        }
    }

    @Test
    void releasesThePlaceInFlightAfterSuccessFailureAndAFailedAudienceLoad() {
        AlarmNotifier single = new AlarmNotifier(
                audiences, List.of(), List.of(new SlackChannel(slack)),
                1, 0, 1, 1, Duration.ofSeconds(5),
                new ProjectWarningThrottle(), new ProjectWarningThrottle());
        ProjectAudience audience = new ProjectAudience("Acme / Shop",
                List.of(recipient(1L, null, true, "https://hooks.slack.com/p7", false)));
        when(audiences.load(7L))
                .thenReturn(audience)
                .thenReturn(audience)
                .thenThrow(new RuntimeException("database down"))
                .thenReturn(audience);
        when(slack.sendNotification(anyString(), anyString()))
                .thenReturn(true)
                .thenThrow(new RuntimeException("slack down"))
                .thenReturn(true);

        for (int i = 0; i < 4; i++) {
            single.notifyProject(7L, Notification.of(TITLE, MESSAGE), EnumSet.of(AlarmChannel.SLACK));
        }

        verify(audiences, times(4)).load(7L);
        verify(slack, times(3)).sendNotification(anyString(), anyString());
    }

    private static void awaitTimedWaiting(Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (thread.getState() != Thread.State.TIMED_WAITING) {
            if (!thread.isAlive() || System.nanoTime() >= deadline) {
                throw new AssertionError("Expected thread to wait for a permit, state=" + thread.getState());
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
    }

    private static Recipient recipient(Long userId, String address, boolean slackOn, String webhook, boolean emailOn) {
        return new Recipient("user" + userId, address, "tr", NotificationSettings.builder()
                .userId(userId).slackEnabled(slackOn).slackWebhook(webhook).emailEnabled(emailOn).build());
    }
}
