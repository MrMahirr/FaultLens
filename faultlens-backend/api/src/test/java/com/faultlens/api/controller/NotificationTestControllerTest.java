package com.faultlens.api.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.dto.SettingsDtos.NotificationSettingsResponse;
import com.faultlens.api.notification.EmailChannel;
import com.faultlens.api.notification.Notification;
import com.faultlens.api.notification.WebhookChannel;
import com.faultlens.api.security.CurrentUser;
import com.faultlens.api.security.NotificationTestRateLimiter;
import com.faultlens.api.security.RateLimitExceededException;
import com.faultlens.api.service.InAppNotificationService;
import com.faultlens.api.service.NotificationSettingsService;
import com.faultlens.api.service.SlackNotificationService;
import com.faultlens.common.exception.FaultLensException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;

class NotificationTestControllerTest {
    private SlackNotificationService slack;
    private EmailChannel emailChannel;
    private WebhookChannel webhookChannel;
    private InAppNotificationService inApp;
    private NotificationSettingsService settingsService;
    private NotificationTestRateLimiter rateLimiter;
    private NotificationTestController controller;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        slack = mock(SlackNotificationService.class);
        emailChannel = mock(EmailChannel.class);
        webhookChannel = mock(WebhookChannel.class);
        inApp = mock(InAppNotificationService.class);
        settingsService = mock(NotificationSettingsService.class);

        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        Map<String, AtomicLong> counters = new ConcurrentHashMap<>();
        when(redis.execute(any(RedisScript.class), anyList(), any())).thenAnswer(inv -> {
            List<String> keys = inv.getArgument(1);
            long count = counters.computeIfAbsent(keys.getFirst(), k -> new AtomicLong()).incrementAndGet();
            return List.of(count, 3600L);
        });
        rateLimiter = new NotificationTestRateLimiter(redis, 10L);
        controller = new NotificationTestController(
                slack, emailChannel, webhookChannel, inApp, settingsService, rateLimiter);
    }

    @Test
    void testEmailRefusesUnverifiedAddressWithEmailNotVerified() {
        CurrentUser user = new CurrentUser(7L, "alice");
        when(settingsService.getByUserId(7L)).thenReturn(new NotificationSettingsResponse(
                true, false, null, false, false, null, false, false, false,
                "alice@example.com", false, true));

        assertThatThrownBy(() -> controller.testEmail(user))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "EMAIL_NOT_VERIFIED");
        verify(emailChannel, never()).sendTo(anyString(), any(Notification.class));
    }

    @Test
    void testEmailSendsToVerifiedAddress() {
        CurrentUser user = new CurrentUser(8L, "bob");
        when(settingsService.getByUserId(8L)).thenReturn(new NotificationSettingsResponse(
                true, false, null, false, false, null, false, false, false,
                "bob@example.com", true, true));
        when(emailChannel.sendTo(anyString(), any(Notification.class))).thenReturn(true);

        var response = controller.testEmail(user);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(emailChannel).sendTo(anyString(), any(Notification.class));
    }

    @Test
    void eleventhTestCallAcrossAllEndpointsIsRateLimited() {
        CurrentUser user = new CurrentUser(9L, "carol");
        when(settingsService.getByUserId(9L)).thenReturn(new NotificationSettingsResponse(
                true, false, null, false, false, null, false, false, false,
                "carol@example.com", true, true));
        when(emailChannel.sendTo(anyString(), any(Notification.class))).thenReturn(true);
        when(slack.sendNotification(anyString(), anyString())).thenReturn(true);
        when(webhookChannel.isAllowed(anyString())).thenReturn(true);
        when(webhookChannel.post(anyString(), any(Notification.class))).thenReturn(true);

        // Spread 10 calls across all test endpoints.
        for (int i = 0; i < 3; i++) {
            assertThat(controller.testEmail(user).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(controller.testSlack(user,
                    new NotificationTestController.SlackTestRequest("https://hooks.slack.com/services/T/B/X"))
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(controller.testWebhook(user,
                    new NotificationTestController.WebhookTestRequest("https://93.184.216.34/hook"))
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        assertThat(controller.testPush(user).getStatusCode()).isEqualTo(HttpStatus.OK);

        // 11th call on any endpoint is 429 RATE_LIMITED.
        assertThatThrownBy(() -> controller.testWebhook(user,
                new NotificationTestController.WebhookTestRequest("https://93.184.216.34/hook")))
                .isInstanceOf(RateLimitExceededException.class)
                .hasFieldOrPropertyWithValue("errorCode", "RATE_LIMITED");
    }
}
