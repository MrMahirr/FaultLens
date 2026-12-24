package com.faultlens.api.service;

import com.faultlens.api.dto.SettingsDtos.NotificationSettingsResponse;
import com.faultlens.api.dto.SettingsDtos.UpdateNotificationRequest;
import com.faultlens.api.model.NotificationSettings;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.notification.EmailChannel;
import com.faultlens.api.notification.WebhookChannel;
import com.faultlens.api.repository.NotificationSettingsRepository;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.common.exception.FaultLensException;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class NotificationSettingsService {

    private final NotificationSettingsRepository settingsRepository;
    private final UserAccountRepository userRepository;
    private final EmailChannel emailChannel;
    private final WebhookChannel webhookChannel;
    private final SystemSettingsService systemSettings;

    /** The language to write to a user in: their own choice, else the installation's. */
    public String languageOf(long userId) {
        String locale = findUser(userId).getLocale();
        return locale != null ? locale : systemSettings.getDefaultLanguageCode();
    }

    /**
     * Returns notification preferences for the given user.
     * Creates default settings if none exist.
     */
    @Transactional
    public NotificationSettingsResponse getByUserId(long userId) {
        UserAccount user = findUser(userId);
        NotificationSettings settings = settingsRepository.findByUserId(user.getId())
                .orElseGet(() -> createDefault(user.getId()));
        return toResponse(settings, user);
    }

    /**
     * Updates notification preferences for the given user.
     *
     * <p>Webhook URL semantics ({@code slackWebhook} and {@code webhookUrl}):
     * <ul>
     *   <li>{@code null} (or omitted) keeps the stored value unchanged (readable or unreadable);</li>
     *   <li>an explicit empty/blank string ({@code ""}) clears the stored value (readable or
     *       unreadable) and resets its unreadable flag;</li>
     *   <li>a valid non-blank URL replaces the stored value and resets its unreadable flag.</li>
     * </ul>
     */
    @Transactional
    public NotificationSettingsResponse update(long userId, UpdateNotificationRequest request) {
        UserAccount user = findUser(userId);
        NotificationSettings settings = settingsRepository.findByUserId(user.getId())
                .orElseGet(() -> createDefault(user.getId()));

        String rawSlack = request.slackWebhook();
        boolean hasNewSlack = rawSlack != null && !rawSlack.isBlank();
        if (hasNewSlack && !SlackWebhookUrls.isAllowed(rawSlack)) {
            throw new FaultLensException(
                    "Slack webhook must be an https://hooks.slack.com/... URL", "INVALID_SLACK_WEBHOOK");
        }
        String rawWebhook = request.webhookUrl();
        String trimmedWebhook = rawWebhook == null ? null : rawWebhook.trim();
        boolean hasNewWebhook = trimmedWebhook != null && !trimmedWebhook.isEmpty();
        if (hasNewWebhook && !webhookChannel.isAllowed(trimmedWebhook)) {
            throw new FaultLensException(
                    "Webhook must be an https URL on a public host", "INVALID_WEBHOOK_URL");
        }

        settings.setEmailEnabled(request.emailEnabled());
        settings.setSlackEnabled(request.slackEnabled());
        if (rawSlack != null) {
            settings.setSlackWebhook(hasNewSlack ? rawSlack : null);
            settings.setSlackWebhookUnreadable(false);
            settings.setUnreadableSlackWebhookCiphertext(null);
        }
        settings.setPushEnabled(request.pushEnabled());
        settings.setMobileEnabled(request.mobileEnabled());
        settings.setWebhookEnabled(request.webhookEnabled());
        if (rawWebhook != null) {
            settings.setWebhookUrl(hasNewWebhook ? trimmedWebhook : null);
            settings.setWebhookUrlUnreadable(false);
            settings.setUnreadableWebhookUrlCiphertext(null);
        }
        settings.setUpdatedAt(Instant.now());

        NotificationSettings saved = settingsRepository.save(settings);
        return toResponse(saved, user);
    }

    /** The caller's account; a deleted one is 401 although its access token is still valid. */
    private UserAccount findUser(long userId) {
        return userRepository.findById(userId)
                .filter(user -> !user.isDeleted())
                .orElseThrow(() -> new BadCredentialsException("User not found"));
    }

    private NotificationSettings createDefault(Long userId) {
        NotificationSettings defaults = NotificationSettings.builder()
                .userId(userId)
                .emailEnabled(true)
                .slackEnabled(false)
                .pushEnabled(false)
                .mobileEnabled(false)
                .updatedAt(Instant.now())
                .build();
        return settingsRepository.save(defaults);
    }

    private NotificationSettingsResponse toResponse(NotificationSettings settings, UserAccount user) {
        return new NotificationSettingsResponse(
                settings.isEmailEnabled(),
                settings.isSlackEnabled(),
                settings.getSlackWebhook(),
                settings.isSlackWebhookUnreadable(),
                settings.isWebhookEnabled(),
                settings.getWebhookUrl(),
                settings.isWebhookUrlUnreadable(),
                settings.isPushEnabled(),
                settings.isMobileEnabled(),
                user.getEmail(),
                user.getEmailVerifiedAt() != null,
                emailChannel.isAvailable()
        );
    }
}
