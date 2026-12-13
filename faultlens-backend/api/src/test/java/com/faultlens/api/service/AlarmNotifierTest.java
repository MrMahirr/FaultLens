package com.faultlens.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.model.AlarmChannel;
import com.faultlens.api.model.NotificationSettings;
import com.faultlens.api.notification.EmailChannel;
import com.faultlens.api.notification.InAppChannel;
import com.faultlens.api.notification.Notification;
import com.faultlens.api.notification.ProjectAudience;
import com.faultlens.api.notification.ProjectAudienceLoader;
import com.faultlens.api.notification.Recipient;
import com.faultlens.api.notification.SlackChannel;
import com.faultlens.api.notification.WebhookChannel;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AlarmNotifierTest {
    private static final String TITLE = "Yeni Kritik Hata Tespit Edildi!";
    private static final String MESSAGE = "Hata Analizi (Grup ID: 42)";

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
                List.of(new SlackChannel(slack), email, webhook), 3, 0);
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

        verify(inApp).broadcastAlarm(eq(7L), eq(TITLE), contains("Grup ID: 42"));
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

        notifier.notifyProject(7L, new Notification("Alarm: x", MESSAGE, "ERROR", Instant.now()),
                EnumSet.of(AlarmChannel.EMAIL));

        verify(inApp, never()).broadcastAlarm(anyLong(), anyString(), anyString());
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
        doThrow(new RuntimeException("ws down")).when(inApp).broadcastAlarm(anyLong(), anyString(), anyString());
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

        verify(slack).sendNotification("https://hooks.slack.com/a", TITLE + "\nProje: Acme / Shop\n" + MESSAGE);
    }

    @Test
    void withoutAnAnswerWhoHasAccessNobodyIsToldPersonally() {
        when(audiences.load(7L)).thenThrow(new RuntimeException("database down"));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Metrics.addRegistry(registry);
        try {
            notifyProject();

            verify(inApp).broadcastAlarm(eq(7L), eq(TITLE), anyString());
            verify(slack, never()).sendNotification(anyString(), anyString());
            verify(email, never()).send(any(), any());
            verify(webhook, never()).send(any(), any());
            assertThat(registry.counter("faultlens.alarms.audience.failures").count()).isEqualTo(1);
        } finally {
            Metrics.removeRegistry(registry);
        }
    }

    private static Recipient recipient(Long userId, String address, boolean slackOn, String webhook, boolean emailOn) {
        return new Recipient("user" + userId, address, NotificationSettings.builder()
                .userId(userId).slackEnabled(slackOn).slackWebhook(webhook).emailEnabled(emailOn).build());
    }
}
