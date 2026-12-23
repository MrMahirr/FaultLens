package com.faultlens.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

public final class SettingsDtos {
    private SettingsDtos() {
    }

    /**
     * The caller's notification preferences. {@code email} is the profile address alarm e-mails
     * go to (only when {@code emailVerified} is {@code true}); {@code emailAvailable} says whether
     * the server has SMTP configured at all; {@code slackWebhookUnreadable} and
     * {@code webhookUrlUnreadable} report whether a stored encrypted webhook could not be
     * decrypted (in which case its URL is returned as {@code null}; sending {@code null}/absent
     * on {@code PUT} keeps the stored value, explicit {@code ""} clears it, and a valid URL
     * replaces it).
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record NotificationSettingsResponse(
            boolean emailEnabled,
            boolean slackEnabled,
            String slackWebhook,
            boolean slackWebhookUnreadable,
            boolean webhookEnabled,
            String webhookUrl,
            boolean webhookUrlUnreadable,
            boolean pushEnabled,
            boolean mobileEnabled,
            String email,
            boolean emailVerified,
            boolean emailAvailable) {
        /** Convenience constructor when neither webhook is unreadable. */
        public NotificationSettingsResponse(
                boolean emailEnabled,
                boolean slackEnabled,
                String slackWebhook,
                boolean webhookEnabled,
                String webhookUrl,
                boolean pushEnabled,
                boolean mobileEnabled,
                String email,
                boolean emailAvailable) {
            this(emailEnabled, slackEnabled, slackWebhook, false,
                    webhookEnabled, webhookUrl, false,
                    pushEnabled, mobileEnabled, email, false, emailAvailable);
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record UpdateNotificationRequest(
            boolean emailEnabled,
            boolean slackEnabled,
            @Size(max = 500) String slackWebhook,
            boolean webhookEnabled,
            @Size(max = 500) String webhookUrl,
            boolean pushEnabled,
            boolean mobileEnabled) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    /**
     * {@code aiAvailable}: whether the AI engine can run at all (AI_ENABLED and an API key). When
     * false, "ai" as default engine falls back to the rule-based engine.
     */
    public record SystemSettingsResponse(
            Integer logRetentionDays,
            String defaultEngine,
            String language,
            boolean aiAvailable,
            QuotasResponse quotas) {
    }

    /** The limits of a workspace, per type (V46). */
    public record QuotasResponse(QuotaLimitsResponse personal, QuotaLimitsResponse company) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record QuotaLimitsResponse(long dailyLines, int projects, int members, int sources) {
    }

    /** What any signed-in user may know of the system settings. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record DefaultLanguageResponse(String language) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record UpdateSystemSettingsRequest(
            @NotNull @Min(0) @Max(3650) Integer logRetentionDays,
            @NotNull @Pattern(regexp = "ai|rule", message = "must be 'ai' or 'rule'") String defaultEngine,
            @NotNull @Pattern(regexp = "tr|en", message = "must be 'tr' or 'en'") String language,
            @Valid QuotasRequest quotas) {
        /** Without limits: the stored ones stay. */
        public UpdateSystemSettingsRequest(Integer logRetentionDays, String defaultEngine, String language) {
            this(logRetentionDays, defaultEngine, language, null);
        }
    }

    /** A missing group or value keeps the stored limit. */
    public record QuotasRequest(@Valid QuotaLimitsRequest personal, @Valid QuotaLimitsRequest company) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record QuotaLimitsRequest(
            @Min(1) Long dailyLines,
            @Min(1) Integer projects,
            @Min(1) Integer members,
            @Min(1) Integer sources) {
    }
}
