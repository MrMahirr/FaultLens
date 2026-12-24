package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.common.text.LocalizedText;
import com.faultlens.api.model.AlarmChannel;
import com.faultlens.api.notification.EmailChannel;
import com.faultlens.api.notification.InAppChannel;
import com.faultlens.api.notification.Notification;
import com.faultlens.api.notification.ProjectAudienceLoader;
import com.faultlens.api.notification.SlackChannel;
import com.faultlens.api.notification.WebhookChannel;
import com.faultlens.api.service.AlarmNotifier;
import com.faultlens.api.service.InAppNotificationService;
import com.faultlens.api.service.SlackNotificationService;
import com.faultlens.api.workspace.WorkspaceProvisioner.ProvisionedWorkspace;
import com.faultlens.api.workspace.WorkspaceType;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;

/**
 * End-to-end verification of P11 / 23 mail-audience and notification test rate-limit hardening:
 * <ul>
 *   <li>Alarm e-mails go only to users with {@code users.email_verified_at IS NOT NULL}, while
 *       unverified members still receive Slack, webhook and in-app notifications;</li>
 *   <li>{@code GET /api/v1/settings/notifications} exposes {@code email_verified};</li>
 *   <li>{@code POST /api/v1/settings/notifications/test/email} refuses unverified addresses with
 *       {@code 400 EMAIL_NOT_VERIFIED};</li>
 *   <li>The 11th call to {@code /api/v1/settings/notifications/test/*} per user per hour answers
 *       {@code 429 RATE_LIMITED} with {@code Retry-After}.</li>
 * </ul>
 */
class VerifiedAlarmMailIT extends AbstractAccountIT {

    @Autowired
    private ProjectAudienceLoader audienceLoader;
    @Autowired
    private EmailChannel emailChannel;

    @AfterEach
    void clearNotificationTestRateLimits() {
        Set<String> keys = redis.keys("faultlens:notification-test-rate:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    @Test
    void unverifiedMemberGetsNoAlarmMailButStillOtherChannelsWhileVerifiedMemberGetsMail() throws Exception {
        String suffix = shortId();
        String verifiedEmail = "alarm-ver-" + suffix + "@corp.test";
        String unverifiedEmail = "alarm-unv-" + suffix + "@corp.test";

        long verifiedId = createActivatedUser("alarm-ver-" + suffix, verifiedEmail, "Pass-1234!", "tr", null, true);
        long unverifiedId = createActivatedUser("alarm-unv-" + suffix, unverifiedEmail, "Pass-1234!", "tr", null, false);
        ProvisionedWorkspace ws = provisionWorkspace(verifiedId, "alarm-ver-" + suffix,
                WorkspaceType.COMPANY, "Alarm Mail Co " + suffix);
        owner.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, 'ADMIN')",
                ws.workspaceId(), unverifiedId);

        String verifiedToken = tokenForUser(verifiedId);
        String unverifiedToken = tokenForUser(unverifiedId);
        String verifiedSlack = "https://hooks.slack.com/services/T1/B1/verified" + suffix;
        String unverifiedSlack = "https://hooks.slack.com/services/T1/B1/unverified" + suffix;
        String unverifiedWebhook = "https://93.184.216.34/hooks/unverified-" + suffix;

        // Configure notification preferences for both members and check email_verified wire field.
        ResponseEntity<JsonNode> verSettings = exchange(HttpMethod.PUT, "/api/v1/settings/notifications",
                verifiedToken, Map.of(
                        "email_enabled", true, "slack_enabled", true, "slack_webhook", verifiedSlack,
                        "webhook_enabled", false, "push_enabled", false, "mobile_enabled", false));
        assertThat(verSettings.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(verSettings.getBody().at("/data/email_verified").asBoolean()).isTrue();

        ResponseEntity<JsonNode> unvSettings = exchange(HttpMethod.PUT, "/api/v1/settings/notifications",
                unverifiedToken, Map.of(
                        "email_enabled", true, "slack_enabled", true, "slack_webhook", unverifiedSlack,
                        "webhook_enabled", true, "webhook_url", unverifiedWebhook,
                        "push_enabled", false, "mobile_enabled", false));
        assertThat(unvSettings.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(unvSettings.getBody().at("/data/email_verified").asBoolean()).isFalse();

        // Test mail: unverified refused with 400 EMAIL_NOT_VERIFIED, verified succeeds.
        ResponseEntity<JsonNode> refusedTestMail = exchange(
                HttpMethod.POST, "/api/v1/settings/notifications/test/email", unverifiedToken, null);
        assertThat(refusedTestMail.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(refusedTestMail.getBody().at("/error/code").asText()).isEqualTo("EMAIL_NOT_VERIFIED");

        ResponseEntity<JsonNode> okTestMail = exchange(
                HttpMethod.POST, "/api/v1/settings/notifications/test/email", verifiedToken, null);
        assertThat(okTestMail.getStatusCode()).isEqualTo(HttpStatus.OK);
        awaitMessageFor(verifiedEmail, "Test e-postası");
        clearMailpit();

        // Dispatch a real alarm using real ProjectAudienceLoader + real EmailChannel (Mailpit),
        // with mocked Slack/Webhook/InApp transports so we can assert delivery to every channel.
        SlackNotificationService mockSlack = mock(SlackNotificationService.class);
        when(mockSlack.sendNotification(anyString(), anyString())).thenReturn(true);
        WebhookChannel mockWebhook = mock(WebhookChannel.class);
        when(mockWebhook.type()).thenReturn(AlarmChannel.WEBHOOK);
        when(mockWebhook.isAvailable()).thenReturn(true);
        when(mockWebhook.accepts(org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> {
            var r = inv.getArgument(0, com.faultlens.api.notification.Recipient.class);
            return r.settings().isWebhookEnabled() && r.settings().getWebhookUrl() != null;
        });
        when(mockWebhook.send(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        InAppNotificationService mockInApp = mock(InAppNotificationService.class);

        AlarmNotifier notifier = new AlarmNotifier(
                audienceLoader,
                List.of(new InAppChannel(mockInApp)),
                List.of(emailChannel, new SlackChannel(mockSlack), mockWebhook),
                1, 0, 20);

        String marker = "AlarmMarker-" + suffix;
        notifier.notifyProject(ws.projectId(), Notification.of(new LocalizedText("Alarm " + marker, null),
                new LocalizedText("Disk full " + marker, null)),
                EnumSet.allOf(AlarmChannel.class));

        // Verified member receives alarm mail; unverified member does NOT.
        awaitMessageFor(verifiedEmail, "Alarm " + marker);
        Thread.sleep(400);
        boolean unverifiedGotMail = listMailpitMessages().stream()
                .anyMatch(msg -> msg.at("/To").toString().toLowerCase().contains(unverifiedEmail.toLowerCase()));
        assertThat(unverifiedGotMail).isFalse();

        // Unverified member STILL receives Slack, webhook, and in-app notifications.
        verify(mockSlack).sendNotification(eq(verifiedSlack), contains(marker));
        verify(mockSlack).sendNotification(eq(unverifiedSlack), contains(marker));
        verify(mockWebhook).send(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.argThat(r -> unverifiedWebhook.equals(r.settings().getWebhookUrl())));
        verify(mockInApp).broadcastAlarm(eq(ws.projectId()), eq(new LocalizedText("Alarm " + marker, null)),
                org.mockito.ArgumentMatchers.argThat(message -> message.tr().contains(marker)));
    }

    @Test
    void eleventhNotificationTestCallAnswers429RateLimitedWithRetryAfter() {
        String suffix = shortId();
        long userId = createActivatedUser("ntest-" + suffix, "ntest-" + suffix + "@corp.test",
                "Pass-1234!", "tr", null, false);
        String token = tokenForUser(userId);

        for (int i = 0; i < 10; i++) {
            String path = switch (i % 4) {
                case 0 -> "/api/v1/settings/notifications/test/push";
                case 1 -> "/api/v1/settings/notifications/test/email";
                case 2 -> "/api/v1/settings/notifications/test/slack";
                default -> "/api/v1/settings/notifications/test/webhook";
            };
            Object body = switch (i % 4) {
                case 2, 3 -> Map.of("webhook_url", "http://127.0.0.1/blocked");
                default -> null;
            };
            ResponseEntity<JsonNode> resp = exchange(HttpMethod.POST, path, token, body);
            assertThat(resp.getStatusCode()).as("call %d to %s", i + 1, path)
                    .isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        }

        ResponseEntity<JsonNode> eleventh = exchange(
                HttpMethod.POST, "/api/v1/settings/notifications/test/push", token, null);
        assertThat(eleventh.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(eleventh.getBody().at("/error/code").asText()).isEqualTo("RATE_LIMITED");
        assertThat(eleventh.getHeaders().getFirst("Retry-After")).isNotBlank();
    }
}
