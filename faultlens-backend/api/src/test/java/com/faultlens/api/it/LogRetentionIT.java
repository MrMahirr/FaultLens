package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.analyzer.model.Analysis;
import com.faultlens.api.model.Alarm;
import com.faultlens.api.model.AlarmStatus;
import com.faultlens.api.service.LogRetentionJob;
import com.faultlens.api.service.SystemSettingsService;
import com.faultlens.common.enums.Severity;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.processor.model.LogEntry;
import com.faultlens.processor.model.LogGroup;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/** Runs the retention job's real SQL against PostgreSQL. */
class LogRetentionIT extends AbstractIntegrationTest {
    @Autowired
    private LogRetentionJob job;
    @Autowired
    private SystemSettingsService settings;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private TransactionTemplate transaction;

    @Test
    void removesExpiredDataAndKeepsRecentOrOpenData() {
        int days = settings.getLogRetentionDays();
        assertThat(days).as("default retention").isPositive();
        Instant old = Instant.now().minus(days + 1, ChronoUnit.DAYS);
        Instant recent = Instant.now().minus(days - 1, ChronoUnit.DAYS);

        // A group whose only entry expires → the group goes too.
        LogGroup expiredGroup = store(group(old));
        LogEntry expired = store(entry("retention-expired", old, expiredGroup.getId()));
        // A group that still has a recent entry stays, even though it was first seen long ago.
        LogGroup liveGroup = store(group(old));
        LogEntry expiredInLiveGroup = store(entry("retention-expired-2", old, liveGroup.getId()));
        LogEntry kept = store(entry("retention-kept", recent, liveGroup.getId()));

        Analysis expiredAnalysis = store(analysis(liveGroup.getId(), null, old)); // group-level, no entry
        Analysis keptAnalysis = store(analysis(liveGroup.getId(), kept.getId(), recent));

        Alarm oldResolved = store(alarm(AlarmStatus.RESOLVED, old));
        Alarm oldActive = store(alarm(AlarmStatus.ACTIVE, old));
        Alarm oldAcknowledged = store(alarm(AlarmStatus.ACKNOWLEDGED, old));
        Alarm recentResolved = store(alarm(AlarmStatus.RESOLVED, recent));

        job.cleanupOldLogs();

        assertThat(row(LogEntry.class, expired.getId())).isEmpty();
        assertThat(row(LogEntry.class, expiredInLiveGroup.getId())).isEmpty();
        assertThat(row(LogEntry.class, kept.getId())).isPresent();

        assertThat(row(LogGroup.class, expiredGroup.getId())).as("left empty and old").isEmpty();
        assertThat(row(LogGroup.class, liveGroup.getId())).as("still has an entry").isPresent();

        assertThat(row(Analysis.class, expiredAnalysis.getId())).isEmpty();
        assertThat(row(Analysis.class, keptAnalysis.getId())).isPresent();

        assertThat(row(Alarm.class, oldResolved.getId())).isEmpty();
        assertThat(row(Alarm.class, oldActive.getId())).as("open alarms are kept").isPresent();
        assertThat(row(Alarm.class, oldAcknowledged.getId())).as("open alarms are kept").isPresent();
        assertThat(row(Alarm.class, recentResolved.getId())).isPresent();
    }

    private <T> T store(T row) {
        TenantContext.runAs(1L, 1L, () -> transaction.executeWithoutResult(status -> entityManager.persist(row)));
        return row;
    }

    private static LogGroup group(Instant seen) {
        return LogGroup.builder()
                .workspaceId(1L)
                .projectId(1L)
                .fingerprint("retention-it-" + UUID.randomUUID())
                .firstMessage("retention")
                .severity(Severity.ERROR)
                .count(1L)
                .firstSeenAt(seen)
                .lastSeenAt(seen)
                .build();
    }

    private static LogEntry entry(String message, Instant timestamp, Long groupId) {
        return LogEntry.builder()
                .workspaceId(1L)
                .projectId(1L)
                .severity(Severity.INFO)
                .message(message)
                .serviceName("retention-it")
                .groupId(groupId)
                .timestamp(timestamp)
                .build();
    }

    private static Analysis analysis(Long groupId, Long entryId, Instant at) {
        return Analysis.builder()
                .workspaceId(1L)
                .projectId(1L)
                .logGroupId(groupId)
                .logEntryId(entryId)
                .rootCause("retention")
                .engineType("RULE_BASED")
                .confidenceScore(0.5)
                .analyzedAt(at)
                .build();
    }

    private static Alarm alarm(AlarmStatus status, Instant triggeredAt) {
        return Alarm.builder()
                .workspaceId(1L)
                .projectId(1L)
                .ruleId("RETENTION_IT")
                .ruleName("retention")
                .severity(Severity.ERROR)
                .status(status)
                .message("retention")
                .triggeredAt(triggeredAt)
                .build();
    }
}
