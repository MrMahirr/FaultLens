package com.faultlens.api.security;

import com.faultlens.api.notification.NotificationSettingsSecrets;
import com.faultlens.api.notification.NotificationSettingsSecrets.ReencryptOutcome;
import com.faultlens.collector.mapper.SourceConfigSecrets;
import com.faultlens.collector.mapper.SourceConfigSecrets.ReencryptResult;
import com.faultlens.common.crypto.SecretCipher;
import com.faultlens.common.tenant.TenantContext;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Startup migration and key-rotation job for stored secrets (P11 / 22A).
 *
 * <p>Re-encrypts every secret in {@code log_sources.config} and
 * {@code notification_settings.{slack_webhook, webhook_url}} that is still plain text or encrypted
 * with a non-current key id.
 *
 * <ul>
 *   <li>Idempotent and safe to re-run after interruption: rows already encrypted with
 *       {@link SecretCipher#currentKeyId()} are left untouched.</li>
 *   <li>Multi-instance safe: every batch takes the transaction-scoped PostgreSQL advisory lock
 *       {@value #ADVISORY_LOCK_NAME} and row-level {@code FOR UPDATE} locks in ascending {@code id}
 *       order.</li>
 *   <li>System scope: {@code log_sources} has row-level security per project, so its batch method
 *       runs under {@link TenantContext#runAsSystem} (listed in {@code SystemScopeTest}).</li>
 *   <li>Never logs secret values or ciphertexts — only counts and row/project ids for failures.</li>
 * </ul>
 */
@Slf4j
@Component
@Order(20)
public class SecretReencryptionJob implements ApplicationRunner {
    static final String ADVISORY_LOCK_NAME = "faultlens:secret-reencryption";
    static final int DEFAULT_BATCH_SIZE = 100;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final SecretCipher secretCipher;
    private final int batchSize;

    @Autowired
    public SecretReencryptionJob(
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            SecretCipher secretCipher,
            @Value("${faultlens.secrets.reencryption-batch-size:" + DEFAULT_BATCH_SIZE + "}") int batchSize) {
        this(jdbc, new TransactionTemplate(transactionManager), secretCipher, batchSize);
    }

    public SecretReencryptionJob(
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            SecretCipher secretCipher) {
        this(jdbc, new TransactionTemplate(transactionManager), secretCipher, DEFAULT_BATCH_SIZE);
    }

    public SecretReencryptionJob(
            JdbcTemplate jdbc,
            TransactionTemplate transaction,
            SecretCipher secretCipher) {
        this(jdbc, transaction, secretCipher, DEFAULT_BATCH_SIZE);
    }

    public SecretReencryptionJob(
            JdbcTemplate jdbc,
            TransactionTemplate transaction,
            SecretCipher secretCipher,
            int batchSize) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.secretCipher = secretCipher;
        this.batchSize = Math.max(1, batchSize);
    }

    public record TableStats(int scanned, int updated, int skipped) {
    }

    public record ReencryptionSummary(TableStats logSources, TableStats notificationSettings) {
    }

    private record BatchOutcome(int scanned, int updated, int skipped, long lastId) {
    }

    private record SourceRow(long id, long projectId, String config) {
    }

    private record NotificationRow(long id, long userId, String slackWebhook, String webhookUrl) {
    }

    @Override
    public void run(ApplicationArguments args) {
        TableStats sources = null;
        TableStats notifications = null;
        try {
            sources = reencryptLogSources();
        } catch (RuntimeException ex) {
            log.error("Secret re-encryption aborted for log_sources during startup (keyId={}, error={}); "
                            + "continuing startup — remaining rows will be retried on next restart",
                    secretCipher.currentKeyId(), ex.getClass().getSimpleName());
        }
        try {
            notifications = reencryptNotificationSettings();
        } catch (RuntimeException ex) {
            log.error("Secret re-encryption aborted for notification_settings during startup (keyId={}, error={}); "
                            + "continuing startup — remaining rows will be retried on next restart",
                    secretCipher.currentKeyId(), ex.getClass().getSimpleName());
        }
        if (sources != null && notifications != null) {
            logFinished(sources, notifications);
        } else {
            log.error("Secret re-encryption completed with errors (keyId={}): "
                            + "log_sources={}, notification_settings={}",
                    secretCipher.currentKeyId(),
                    sources != null ? formatStats(sources) : "FAILED",
                    notifications != null ? formatStats(notifications) : "FAILED");
        }
    }

    /**
     * Re-encrypts all plain-text and non-current-key secrets in {@code log_sources} and
     * {@code notification_settings} in locked batches. Database/transaction errors propagate to the
     * caller so a failed batch transaction rolls back cleanly.
     */
    public ReencryptionSummary reencryptAll() {
        TableStats sources = reencryptLogSources();
        TableStats notifications = reencryptNotificationSettings();
        logFinished(sources, notifications);
        return new ReencryptionSummary(sources, notifications);
    }

    private void logFinished(TableStats sources, TableStats notifications) {
        log.info("Secret re-encryption finished (keyId={}): "
                        + "log_sources {}, notification_settings {}",
                secretCipher.currentKeyId(),
                formatStats(sources),
                formatStats(notifications));
    }

    private static String formatStats(TableStats stats) {
        return "scanned=" + stats.scanned() + " updated=" + stats.updated() + " skipped=" + stats.skipped();
    }

    private TableStats reencryptLogSources() {
        int scanned = 0;
        int updated = 0;
        int skipped = 0;
        long afterId = Long.MIN_VALUE;
        while (true) {
            BatchOutcome batch = reencryptLogSourcesBatch(afterId);
            scanned += batch.scanned();
            updated += batch.updated();
            skipped += batch.skipped();
            if (batch.scanned() < batchSize || batch.lastId() <= afterId) {
                return new TableStats(scanned, updated, skipped);
            }
            afterId = batch.lastId();
        }
    }

    private BatchOutcome reencryptLogSourcesBatch(long afterId) {
        return TenantContext.runAsSystem(
                "re-encrypt stored secrets in log_sources across all projects",
                () -> transaction.execute(status -> {
                    acquireAdvisoryLock();
                    List<SourceRow> rows = jdbc.query(
                            "SELECT id, project_id, config::text AS config FROM log_sources "
                                    + "WHERE id > ? ORDER BY id LIMIT ? FOR UPDATE",
                            (rs, rowNum) -> new SourceRow(
                                    rs.getLong("id"), rs.getLong("project_id"), rs.getString("config")),
                            afterId, batchSize);
                    int updated = 0;
                    int skipped = 0;
                    long lastId = afterId;
                    for (SourceRow row : rows) {
                        lastId = row.id();
                        ReencryptResult result;
                        try {
                            result = reencryptSourceConfig(row.id(), row.projectId(), row.config());
                        } catch (RuntimeException ex) {
                            skipped++;
                            log.warn("Skipped log_sources row {} (project {}) due to unexpected {}",
                                    row.id(), row.projectId(), ex.getClass().getSimpleName());
                            continue;
                        }
                        if (result.updatedConfig().isPresent()) {
                            jdbc.update("UPDATE log_sources SET config = ?::jsonb WHERE id = ? AND project_id = ?",
                                    result.updatedConfig().get(), row.id(), row.projectId());
                            updated++;
                        }
                        if (result.hasUnreadableFields()) {
                            skipped++;
                            log.warn("Skipped {} unreadable secret field(s) in log_sources row {} (project {}): {}",
                                    result.unreadableFields(), row.id(), row.projectId(),
                                    String.join("; ", result.errors()));
                        }
                    }
                    return new BatchOutcome(rows.size(), updated, skipped, lastId);
                }));
    }

    private TableStats reencryptNotificationSettings() {
        int scanned = 0;
        int updated = 0;
        int skipped = 0;
        long afterId = Long.MIN_VALUE;
        while (true) {
            BatchOutcome batch = reencryptNotificationSettingsBatch(afterId);
            scanned += batch.scanned();
            updated += batch.updated();
            skipped += batch.skipped();
            if (batch.scanned() < batchSize || batch.lastId() <= afterId) {
                return new TableStats(scanned, updated, skipped);
            }
            afterId = batch.lastId();
        }
    }

    private BatchOutcome reencryptNotificationSettingsBatch(long afterId) {
        return transaction.execute(status -> {
            acquireAdvisoryLock();
            List<NotificationRow> rows = jdbc.query(
                    "SELECT id, user_id, slack_webhook, webhook_url FROM notification_settings "
                            + "WHERE id > ? ORDER BY id LIMIT ? FOR UPDATE",
                    (rs, rowNum) -> new NotificationRow(
                            rs.getLong("id"), rs.getLong("user_id"),
                            rs.getString("slack_webhook"), rs.getString("webhook_url")),
                    afterId, batchSize);
            int updated = 0;
            int skipped = 0;
            long lastId = afterId;
            for (NotificationRow row : rows) {
                lastId = row.id();
                ReencryptOutcome slack;
                ReencryptOutcome webhook;
                try {
                    slack = reencryptNotificationColumn(
                            row.id(), row.slackWebhook(), row.userId(),
                            NotificationSettingsSecrets.COLUMN_SLACK_WEBHOOK);
                    webhook = reencryptNotificationColumn(
                            row.id(), row.webhookUrl(), row.userId(),
                            NotificationSettingsSecrets.COLUMN_WEBHOOK_URL);
                } catch (RuntimeException ex) {
                    skipped++;
                    log.warn("Skipped notification_settings row {} (user {}) due to unexpected {}",
                            row.id(), row.userId(), ex.getClass().getSimpleName());
                    continue;
                }

                if (slack.unreadable()) {
                    log.warn("Skipped unreadable {} in notification_settings row {} (user {}): {}",
                            NotificationSettingsSecrets.COLUMN_SLACK_WEBHOOK,
                            row.id(), row.userId(), slack.errorMessage());
                }
                if (webhook.unreadable()) {
                    log.warn("Skipped unreadable {} in notification_settings row {} (user {}): {}",
                            NotificationSettingsSecrets.COLUMN_WEBHOOK_URL,
                            row.id(), row.userId(), webhook.errorMessage());
                }
                if (slack.unreadable() || webhook.unreadable()) {
                    skipped++;
                }
                if (slack.changed() || webhook.changed()) {
                    jdbc.update("UPDATE notification_settings SET slack_webhook = ?, webhook_url = ? WHERE id = ?",
                            slack.value(), webhook.value(), row.id());
                    updated++;
                }
            }
            return new BatchOutcome(rows.size(), updated, skipped, lastId);
        });
    }

    ReencryptResult reencryptSourceConfig(long rowId, long projectId, String config) {
        return SourceConfigSecrets.reencryptSecretsWithReport(config, projectId, secretCipher);
    }

    ReencryptOutcome reencryptNotificationColumn(long rowId, String value, long userId, String column) {
        return NotificationSettingsSecrets.reencrypt(value, userId, column, secretCipher);
    }

    private void acquireAdvisoryLock() {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtext(?))::text", String.class, ADVISORY_LOCK_NAME);
    }
}
