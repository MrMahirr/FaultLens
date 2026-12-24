package com.faultlens.api.notification;

import static com.faultlens.api.workspace.ProjectAccessSql.PROJECT_ACCESS;

import com.faultlens.api.model.NotificationSettings;
import com.faultlens.api.notification.NotificationSettingsSecrets.DecryptOutcome;
import com.faultlens.common.crypto.SecretCipher;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Loads the users an alarm of a project may be sent to: those with access to it right now, by the
 * same rule as every request ({@code ProjectAccessSql}). One query for access, address and opt-ins,
 * so there is no moment in which a recipient is known but their access is not.
 *
 * <p>E-mail addresses are populated only when {@code users.email_verified_at IS NOT NULL}
 * (P11 / 23), so alarm e-mails with log content never go to unconfirmed addresses while other
 * channels of the same user keep working. {@link ProjectAudience#unverifiedEmailCount()} reports
 * how many opted-in members were skipped for having an unverified address so the caller can warn
 * only when e-mail is actually used.
 *
 * <p>Decrypts {@code slack_webhook} and {@code webhook_url} for enabled channels (P11 / 22A). A
 * channel whose stored secret cannot be decrypted is skipped with a warning (never logging values)
 * while other channels and recipients continue unaffected.
 */
@Slf4j
@Component
public class ProjectAudienceLoader {
    private static final String AUDIENCE = """
            SELECT w.name || ' / ' || p.name AS project_name, u.username,
                   CASE WHEN u.email_verified_at IS NOT NULL THEN u.email END AS email,
                   (s.email_enabled AND u.email IS NOT NULL AND btrim(u.email) <> '' AND u.email_verified_at IS NULL) AS email_unverified,
                   s.user_id,
                   COALESCE(u.locale, (SELECT language FROM system_settings ORDER BY id LIMIT 1)) AS locale,
                   s.email_enabled, s.slack_enabled, s.slack_webhook, s.webhook_enabled, s.webhook_url
              FROM %s access
              JOIN projects p ON p.id = access.project_id
              JOIN workspaces w ON w.id = access.workspace_id
              JOIN users u ON u.id = access.user_id
              JOIN notification_settings s ON s.user_id = u.id
             WHERE access.project_id = ?
             ORDER BY u.id
            """.formatted(PROJECT_ACCESS);

    private record Row(String projectName, Recipient recipient, boolean skippedUnverifiedEmail) {
    }

    private final JdbcTemplate jdbc;
    private final SecretCipher secretCipher;

    public ProjectAudienceLoader(JdbcTemplate jdbc, SecretCipher secretCipher) {
        this.jdbc = jdbc;
        this.secretCipher = secretCipher;
    }

    public ProjectAudience load(long projectId) {
        List<Row> rows = jdbc.query(AUDIENCE, (rs, row) -> {
            long userId = rs.getLong("user_id");
            boolean slackEnabled = rs.getBoolean("slack_enabled");
            boolean webhookEnabled = rs.getBoolean("webhook_enabled");
            String slackWebhook = decryptChannelSecret(
                    userId, NotificationSettingsSecrets.COLUMN_SLACK_WEBHOOK,
                    rs.getString("slack_webhook"), slackEnabled);
            String webhookUrl = decryptChannelSecret(
                    userId, NotificationSettingsSecrets.COLUMN_WEBHOOK_URL,
                    rs.getString("webhook_url"), webhookEnabled);
            return new Row(
                    rs.getString("project_name"),
                    new Recipient(
                            rs.getString("username"), rs.getString("email"), rs.getString("locale"),
                            NotificationSettings.builder()
                                    .userId(userId)
                                    .emailEnabled(rs.getBoolean("email_enabled"))
                                    .slackEnabled(slackEnabled)
                                    .slackWebhook(slackWebhook)
                                    .webhookEnabled(webhookEnabled)
                                    .webhookUrl(webhookUrl)
                                    .build()),
                    rs.getBoolean("email_unverified"));
        }, projectId);
        long unverifiedCount = rows.stream().filter(Row::skippedUnverifiedEmail).count();
        return new ProjectAudience(rows.isEmpty() ? null : rows.getFirst().projectName(),
                rows.stream().map(Row::recipient).toList(), unverifiedCount);
    }

    private String decryptChannelSecret(long userId, String column, String storedValue, boolean enabled) {
        if (!enabled) {
            return null;
        }
        DecryptOutcome outcome = NotificationSettingsSecrets.decrypt(storedValue, userId, column, secretCipher);
        if (outcome.unreadable()) {
            log.warn("Skipping notification channel '{}' for user {}: stored secret could not be decrypted ({})",
                    column, userId, outcome.errorMessage());
            return null;
        }
        return outcome.value();
    }
}
