package com.faultlens.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.dto.SettingsDtos.NotificationSettingsResponse;
import com.faultlens.api.dto.SettingsDtos.UpdateNotificationRequest;
import com.faultlens.api.model.NotificationSettings;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.notification.EmailChannel;
import com.faultlens.api.notification.WebhookChannel;
import com.faultlens.api.repository.NotificationSettingsRepository;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.common.exception.FaultLensException;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link NotificationSettingsService} webhook update semantics:
 * {@code null} (field absent) keeps the stored value (readable or unreadable),
 * explicit {@code ""} clears it (readable or unreadable), and a valid URL replaces it.
 */
class NotificationSettingsServiceTest {
    private static final long USER_ID = 42L;
    private static final String SLACK_URL = "https://hooks.slack.com/services/T1/B1/secret1";
    private static final String NEW_SLACK_URL = "https://hooks.slack.com/services/T2/B2/secret2";
    private static final String WEBHOOK_URL = "https://alerts.example.com/hook/one";
    private static final String NEW_WEBHOOK_URL = "https://alerts.example.com/hook/two";

    private NotificationSettingsRepository settingsRepository;
    private UserAccountRepository userRepository;
    private EmailChannel emailChannel;
    private WebhookChannel webhookChannel;
    private NotificationSettingsService service;
    private SystemSettingsService systemSettings;

    @BeforeEach
    void setUp() {
        settingsRepository = mock(NotificationSettingsRepository.class);
        userRepository = mock(UserAccountRepository.class);
        emailChannel = mock(EmailChannel.class);
        webhookChannel = mock(WebhookChannel.class);
        systemSettings = mock(SystemSettingsService.class);
        service = new NotificationSettingsService(settingsRepository, userRepository, emailChannel, webhookChannel,
                systemSettings);

        UserAccount user = UserAccount.builder().id(USER_ID).username("alice").email("alice@example.com").build();
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
        when(emailChannel.isAvailable()).thenReturn(true);
        when(webhookChannel.isAllowed(WEBHOOK_URL)).thenReturn(true);
        when(webhookChannel.isAllowed(NEW_WEBHOOK_URL)).thenReturn(true);
        when(settingsRepository.save(any(NotificationSettings.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void writesInTheUsersLanguageAndOtherwiseInTheInstallations() {
        when(systemSettings.getDefaultLanguageCode()).thenReturn("en");
        assertThat(service.languageOf(USER_ID)).isEqualTo("en");

        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(
                UserAccount.builder().id(USER_ID).username("alice").locale("tr").build()));
        assertThat(service.languageOf(USER_ID)).isEqualTo("tr");
    }

    @Test
    void nullKeepsStoredReadableWebhooks() {
        NotificationSettings stored = NotificationSettings.builder()
                .id(1L).userId(USER_ID)
                .slackEnabled(true).slackWebhook(SLACK_URL)
                .webhookEnabled(true).webhookUrl(WEBHOOK_URL)
                .build();
        when(settingsRepository.findByUserId(USER_ID)).thenReturn(Optional.of(stored));

        NotificationSettingsResponse resp = service.update(USER_ID, new UpdateNotificationRequest(
                true, true, null, true, null, true, false));

        assertThat(resp.slackWebhook()).isEqualTo(SLACK_URL);
        assertThat(resp.slackWebhookUnreadable()).isFalse();
        assertThat(resp.webhookUrl()).isEqualTo(WEBHOOK_URL);
        assertThat(resp.webhookUrlUnreadable()).isFalse();
        assertThat(resp.pushEnabled()).isTrue();
    }

    @Test
    void nullKeepsStoredUnreadableWebhooksAndCiphertexts() {
        NotificationSettings stored = NotificationSettings.builder()
                .id(1L).userId(USER_ID)
                .slackEnabled(true).slackWebhook(null).slackWebhookUnreadable(true)
                .unreadableSlackWebhookCiphertext("enc:v1:missing:slack")
                .webhookEnabled(true).webhookUrl(null).webhookUrlUnreadable(true)
                .unreadableWebhookUrlCiphertext("enc:v1:missing:webhook")
                .build();
        when(settingsRepository.findByUserId(USER_ID)).thenReturn(Optional.of(stored));

        NotificationSettingsResponse resp = service.update(USER_ID, new UpdateNotificationRequest(
                true, true, null, true, null, true, true));

        assertThat(resp.slackWebhook()).isNull();
        assertThat(resp.slackWebhookUnreadable()).isTrue();
        assertThat(stored.getUnreadableSlackWebhookCiphertext()).isEqualTo("enc:v1:missing:slack");
        assertThat(resp.webhookUrl()).isNull();
        assertThat(resp.webhookUrlUnreadable()).isTrue();
        assertThat(stored.getUnreadableWebhookUrlCiphertext()).isEqualTo("enc:v1:missing:webhook");
    }

    @Test
    void explicitEmptyStringClearsBothReadableAndUnreadableWebhooks() {
        NotificationSettings stored = NotificationSettings.builder()
                .id(1L).userId(USER_ID)
                .slackEnabled(true).slackWebhook(null).slackWebhookUnreadable(true)
                .unreadableSlackWebhookCiphertext("enc:v1:missing:slack")
                .webhookEnabled(true).webhookUrl(WEBHOOK_URL).webhookUrlUnreadable(false)
                .build();
        when(settingsRepository.findByUserId(USER_ID)).thenReturn(Optional.of(stored));

        NotificationSettingsResponse resp = service.update(USER_ID, new UpdateNotificationRequest(
                true, false, "", false, "", false, false));

        assertThat(resp.slackWebhook()).isNull();
        assertThat(resp.slackWebhookUnreadable()).isFalse();
        assertThat(stored.getUnreadableSlackWebhookCiphertext()).isNull();
        assertThat(resp.webhookUrl()).isNull();
        assertThat(resp.webhookUrlUnreadable()).isFalse();
    }

    @Test
    void validUrlReplacesReadableOrUnreadableWebhookAndClearsUnreadableFlag() {
        NotificationSettings stored = NotificationSettings.builder()
                .id(1L).userId(USER_ID)
                .slackEnabled(true).slackWebhook(null).slackWebhookUnreadable(true)
                .unreadableSlackWebhookCiphertext("enc:v1:missing:slack")
                .webhookEnabled(true).webhookUrl(null).webhookUrlUnreadable(true)
                .unreadableWebhookUrlCiphertext("enc:v1:missing:webhook")
                .build();
        when(settingsRepository.findByUserId(USER_ID)).thenReturn(Optional.of(stored));

        NotificationSettingsResponse resp = service.update(USER_ID, new UpdateNotificationRequest(
                true, true, NEW_SLACK_URL, true, " " + NEW_WEBHOOK_URL + " ", false, false));

        assertThat(resp.slackWebhook()).isEqualTo(NEW_SLACK_URL);
        assertThat(resp.slackWebhookUnreadable()).isFalse();
        assertThat(stored.getUnreadableSlackWebhookCiphertext()).isNull();
        assertThat(resp.webhookUrl()).isEqualTo(NEW_WEBHOOK_URL);
        assertThat(resp.webhookUrlUnreadable()).isFalse();
        assertThat(stored.getUnreadableWebhookUrlCiphertext()).isNull();
    }

    @Test
    void rejectsInvalidWebhookUrlsWithoutSaving() {
        NotificationSettings stored = NotificationSettings.builder().id(1L).userId(USER_ID).build();
        when(settingsRepository.findByUserId(USER_ID)).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> service.update(USER_ID, new UpdateNotificationRequest(
                true, true, "https://evil.example/not-slack", false, null, false, false)))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_SLACK_WEBHOOK");

        assertThatThrownBy(() -> service.update(USER_ID, new UpdateNotificationRequest(
                true, false, null, true, "http://127.0.0.1/internal", false, false)))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_WEBHOOK_URL");

        verify(settingsRepository, never()).save(any());
    }

    @Test
    void reportsEmailVerifiedFromUserAccount() {
        NotificationSettings stored = NotificationSettings.builder().id(1L).userId(USER_ID).build();
        when(settingsRepository.findByUserId(USER_ID)).thenReturn(Optional.of(stored));

        assertThat(service.getByUserId(USER_ID).emailVerified()).isFalse();

        UserAccount verified = UserAccount.builder()
                .id(USER_ID).username("alice").email("alice@example.com")
                .emailVerifiedAt(java.time.Instant.now()).build();
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(verified));

        assertThat(service.getByUserId(USER_ID).emailVerified()).isTrue();
    }
}
