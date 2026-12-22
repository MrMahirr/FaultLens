package com.faultlens.api.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.faultlens.common.crypto.SecretAad;
import com.faultlens.common.crypto.SecretCipher;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class ProjectAudienceLoaderTest {
    private static final SecretCipher CIPHER = new SecretCipher(
            "k1", "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));

    @Test
    @SuppressWarnings("unchecked")
    void skipsOnlyUnreadableNotificationChannelWhileKeepingOtherChannelsAndUsersWorking() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ProjectAudienceLoader loader = new ProjectAudienceLoader(jdbc, CIPHER);

        String aliceSlackEnc = CIPHER.encrypt(
                "https://hooks.slack.com/services/T1/B1/alice-secret",
                SecretAad.notificationSettings(1L, NotificationSettingsSecrets.COLUMN_SLACK_WEBHOOK));
        // Copied from user 1 into user 2's row: AAD mismatches for user 2.
        String bobCopiedSlackEnc = aliceSlackEnc;
        String bobValidWebhookEnc = CIPHER.encrypt(
                "https://alerts.example.com/hook/bob",
                SecretAad.notificationSettings(2L, NotificationSettingsSecrets.COLUMN_WEBHOOK_URL));

        when(jdbc.query(anyString(), any(RowMapper.class), eq(7L))).thenAnswer(inv -> {
            RowMapper<?> mapper = inv.getArgument(1);
            ResultSet rs1 = row("Acme / Shop", "alice", "alice@example.com", 1L,
                    true, true, aliceSlackEnc, false, null);
            ResultSet rs2 = row("Acme / Shop", "bob", "bob@example.com", 2L,
                    true, true, bobCopiedSlackEnc, true, bobValidWebhookEnc);
            return List.of(mapper.mapRow(rs1, 0), mapper.mapRow(rs2, 1));
        });

        ProjectAudience audience = loader.load(7L);

        assertThat(audience.projectName()).isEqualTo("Acme / Shop");
        assertThat(audience.recipients()).hasSize(2);

        Recipient alice = audience.recipients().get(0);
        assertThat(alice.settings().getSlackWebhook()).isEqualTo("https://hooks.slack.com/services/T1/B1/alice-secret");
        assertThat(alice.settings().isEmailEnabled()).isTrue();

        Recipient bob = audience.recipients().get(1);
        // Bob's unreadable Slack webhook is skipped (null -> SlackChannel.accepts returns false),
        // while Bob's valid generic webhook and email stay usable.
        assertThat(bob.settings().getSlackWebhook()).isNull();
        assertThat(bob.settings().getWebhookUrl()).isEqualTo("https://alerts.example.com/hook/bob");
        assertThat(bob.settings().isEmailEnabled()).isTrue();
    }

    private static ResultSet row(
            String projectName, String username, String email, long userId,
            boolean emailEnabled, boolean slackEnabled, String slackWebhook,
            boolean webhookEnabled, String webhookUrl) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("project_name")).thenReturn(projectName);
        when(rs.getString("username")).thenReturn(username);
        when(rs.getString("email")).thenReturn(email);
        when(rs.getLong("user_id")).thenReturn(userId);
        when(rs.getBoolean("email_enabled")).thenReturn(emailEnabled);
        when(rs.getBoolean("slack_enabled")).thenReturn(slackEnabled);
        when(rs.getString("slack_webhook")).thenReturn(slackWebhook);
        when(rs.getBoolean("webhook_enabled")).thenReturn(webhookEnabled);
        when(rs.getString("webhook_url")).thenReturn(webhookUrl);
        return rs;
    }
}
