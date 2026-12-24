package com.faultlens.api.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.faultlens.api.notification.NotificationSettingsSecrets.ReencryptOutcome;
import com.faultlens.api.security.SecretReencryptionJob.ReencryptionSummary;
import com.faultlens.collector.mapper.SourceConfigSecrets.ReencryptResult;
import com.faultlens.common.crypto.SecretCipher;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Verifies {@link SecretReencryptionJob} catches unexpected crypto/JSON {@link RuntimeException}s
 * per row without leaking secret values, lets {@link DataAccessException} from {@code jdbc.update}
 * propagate so failed SQL batches roll back cleanly, and logs an {@code ERROR} in
 * {@link SecretReencryptionJob#run(ApplicationArguments)} without crashing startup or looping.
 */
class SecretReencryptionJobTest {
    private static final SecretCipher CIPHER = new SecretCipher(
            "k1", "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));

    @Test
    @SuppressWarnings("unchecked")
    void catchesUnexpectedCryptoRuntimeExceptionPerRowLogsOnlyIdsAndTerminatesAcrossBatches() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), eq(String.class), eq(SecretReencryptionJob.ADVISORY_LOCK_NAME)))
                .thenReturn(List.of(""));

        List<Long> updatedSources = new ArrayList<>();
        List<Long> updatedNotifications = new ArrayList<>();

        // 5 log_sources rows across 3 batches (batchSize = 2); row 2 throws during crypto/JSON work,
        // row 3 has legacy non-text secret scalars (encrypted as JSON text), row 4 has unreadable ciphertext.
        when(jdbc.query(anyString(), any(RowMapper.class), any(), eq(2))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            RowMapper<?> mapper = inv.getArgument(1);
            long afterId = inv.getArgument(2);
            if (sql.contains("FROM log_sources")) {
                List<Object[]> all = List.of(
                        new Object[] {1L, 10L, "{\"password\":\"plain-1\"}"},
                        new Object[] {2L, 10L, "{\"password\":\"plain-2-throws\"}"},
                        new Object[] {3L, 10L, "{\"password\":[1,2],\"apiKey\":42}"},
                        new Object[] {4L, 10L, "{\"password\":\"enc:v1:missing:AAAA\"}"},
                        new Object[] {5L, 10L, "{\"password\":\"plain-5\"}"});
                List<Object> page = new ArrayList<>();
                for (Object[] r : all) {
                    if ((Long) r[0] > afterId && page.size() < 2) {
                        ResultSet rs = mock(ResultSet.class);
                        when(rs.getLong("id")).thenReturn((Long) r[0]);
                        when(rs.getLong("project_id")).thenReturn((Long) r[1]);
                        when(rs.getString("config")).thenReturn((String) r[2]);
                        page.add(mapper.mapRow(rs, page.size()));
                    }
                }
                return page;
            }
            // 3 notification_settings rows across 2 batches; row 12 throws during crypto work.
            List<Object[]> all = List.of(
                    new Object[] {11L, 101L, "https://hooks.slack.com/services/T/B/ok1", null},
                    new Object[] {12L, 102L, "https://hooks.slack.com/services/T/B/secret-do-not-log", null},
                    new Object[] {13L, 103L, "https://hooks.slack.com/services/T/B/ok3", null});
            List<Object> page = new ArrayList<>();
            for (Object[] r : all) {
                if ((Long) r[0] > afterId && page.size() < 2) {
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getLong("id")).thenReturn((Long) r[0]);
                    when(rs.getLong("user_id")).thenReturn((Long) r[1]);
                    when(rs.getString("slack_webhook")).thenReturn((String) r[2]);
                    when(rs.getString("webhook_url")).thenReturn((String) r[3]);
                    page.add(mapper.mapRow(rs, page.size()));
                }
            }
            return page;
        });

        when(jdbc.update(anyString(), nullable(Object.class), nullable(Object.class), nullable(Object.class)))
                .thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            if (sql.contains("UPDATE log_sources")) {
                updatedSources.add(inv.getArgument(2));
                return 1;
            }
            updatedNotifications.add(inv.getArgument(3));
            return 1;
        });

        Logger logger = (Logger) LoggerFactory.getLogger(SecretReencryptionJob.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            SecretReencryptionJob job = new SecretReencryptionJob(jdbc, noopTx(), CIPHER, 2) {
                @Override
                ReencryptResult reencryptSourceConfig(long rowId, long projectId, String config) {
                    if (rowId == 2L) {
                        throw new IllegalStateException("boom containing super-secret-source-value");
                    }
                    return super.reencryptSourceConfig(rowId, projectId, config);
                }

                @Override
                ReencryptOutcome reencryptNotificationColumn(long rowId, String value, long userId, String column) {
                    if (rowId == 12L) {
                        throw new IllegalStateException("boom containing secret-do-not-log");
                    }
                    return super.reencryptNotificationColumn(rowId, value, userId, column);
                }
            };
            ReencryptionSummary summary = job.reencryptAll();

            assertThat(summary.logSources().scanned()).isEqualTo(5);
            assertThat(summary.logSources().updated()).isEqualTo(3); // rows 1, 3 (legacy non-text scalars), 5
            assertThat(summary.logSources().skipped()).isEqualTo(2); // row 2 (RuntimeException) + row 4 (unreadable)
            assertThat(updatedSources).containsExactly(1L, 3L, 5L);

            assertThat(summary.notificationSettings().scanned()).isEqualTo(3);
            assertThat(summary.notificationSettings().updated()).isEqualTo(2);
            assertThat(summary.notificationSettings().skipped()).isEqualTo(1); // row 12 (RuntimeException)
            assertThat(updatedNotifications).containsExactly(11L, 13L);

            String logs = appender.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .reduce("", (a, b) -> a + "\n" + b);
            assertThat(logs)
                    .contains("row 2 (project 10)")
                    .contains("row 4 (project 10)")
                    .contains("row 12 (user 102)")
                    .doesNotContain("super-secret-source-value")
                    .doesNotContain("secret-do-not-log")
                    .doesNotContain("plain-1");
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void propagatesDataAccessExceptionFromJdbcUpdateAndStartupRunnerLogsErrorWithoutCrashing() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), eq(String.class), eq(SecretReencryptionJob.ADVISORY_LOCK_NAME)))
                .thenReturn(List.of(""));

        List<Long> attemptedSourceUpdates = new ArrayList<>();
        List<Long> updatedNotifications = new ArrayList<>();

        // Batch of 3 log_sources rows; row 2 fails inside jdbc.update -> row 3 must NOT be updated
        // in the aborted batch transaction.
        when(jdbc.query(anyString(), any(RowMapper.class), any(), eq(10))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            RowMapper<?> mapper = inv.getArgument(1);
            long afterId = inv.getArgument(2);
            if (sql.contains("FROM log_sources")) {
                if (afterId >= 3L) {
                    return List.of();
                }
                List<Object[]> all = List.of(
                        new Object[] {1L, 10L, "{\"password\":\"plain-1\"}"},
                        new Object[] {2L, 10L, "{\"password\":\"plain-2\"}"},
                        new Object[] {3L, 10L, "{\"password\":\"plain-3\"}"});
                List<Object> page = new ArrayList<>();
                for (Object[] r : all) {
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getLong("id")).thenReturn((Long) r[0]);
                    when(rs.getLong("project_id")).thenReturn((Long) r[1]);
                    when(rs.getString("config")).thenReturn((String) r[2]);
                    page.add(mapper.mapRow(rs, page.size()));
                }
                return page;
            }
            if (afterId >= 11L) {
                return List.of();
            }
            ResultSet rs = mock(ResultSet.class);
            when(rs.getLong("id")).thenReturn(11L);
            when(rs.getLong("user_id")).thenReturn(101L);
            when(rs.getString("slack_webhook")).thenReturn("https://hooks.slack.com/services/T/B/ok1");
            when(rs.getString("webhook_url")).thenReturn(null);
            return List.of(mapper.mapRow(rs, 0));
        });

        when(jdbc.update(anyString(), nullable(Object.class), nullable(Object.class), nullable(Object.class)))
                .thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            if (sql.contains("UPDATE log_sources")) {
                long id = inv.getArgument(2);
                attemptedSourceUpdates.add(id);
                if (id == 2L) {
                    throw new DataIntegrityViolationException("simulated sql failure");
                }
                return 1;
            }
            updatedNotifications.add(inv.getArgument(3));
            return 1;
        });

        SecretReencryptionJob job = new SecretReencryptionJob(jdbc, noopTx(), CIPHER, 10);

        // Direct call propagates DataAccessException immediately without continuing in the aborted transaction.
        assertThatThrownBy(job::reencryptAll).isInstanceOf(DataAccessException.class);
        assertThat(attemptedSourceUpdates).containsExactly(1L, 2L);
        assertThat(updatedNotifications).isEmpty();

        // ApplicationRunner.run logs an ERROR, continues to notification_settings, does not loop, and does not crash.
        attemptedSourceUpdates.clear();
        Logger logger = (Logger) LoggerFactory.getLogger(SecretReencryptionJob.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            job.run(mock(ApplicationArguments.class));

            assertThat(attemptedSourceUpdates).containsExactly(1L, 2L);
            assertThat(updatedNotifications).containsExactly(11L);
            assertThat(appender.list).anySatisfy(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.ERROR);
                assertThat(event.getFormattedMessage())
                        .contains("log_sources")
                        .contains("DataIntegrityViolationException");
            });
            assertThat(appender.list).noneSatisfy(event ->
                    assertThat(event.getFormattedMessage()).contains("Secret re-encryption finished"));
        } finally {
            logger.detachAppender(appender);
        }
    }

    private static TransactionTemplate noopTx() {
        return new TransactionTemplate() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                return action.doInTransaction(mock(TransactionStatus.class));
            }
        };
    }
}
