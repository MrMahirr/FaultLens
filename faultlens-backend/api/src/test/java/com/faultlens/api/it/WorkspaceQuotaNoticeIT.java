package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.faultlens.api.mail.AccountMailer;
import com.faultlens.api.quota.QuotaNoticeStore;
import com.faultlens.api.quota.QuotaService;
import com.faultlens.api.quota.RedisDailyLineQuota;
import com.faultlens.api.quota.WorkspaceQuotaNoticeJob;
import com.faultlens.api.service.InAppNotificationService;
import com.faultlens.api.workspace.WorkspaceType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * The notices at 80 % and 100 % of the daily lines (P11 / 22): who gets them, once per UTC day and
 * threshold, by e-mail (read back from Mailpit) and in the open dashboards (a mock). The job runs here with a
 * clock the test sets, over the real database, Redis and mail queue.
 */
class WorkspaceQuotaNoticeIT extends AbstractAccountIT {
    private static final String LIMITS = "quota_company_daily_lines";

    @Autowired
    private QuotaService quota;
    @Autowired
    private QuotaNoticeStore store;
    @Autowired
    private AccountMailer mailer;
    @Autowired
    private com.faultlens.api.service.SystemSettingsService settings;

    private final AtomicReference<Instant> now = new AtomicReference<>();
    private final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    };
    private RedisDailyLineQuota lines;
    private InAppNotificationService inApp;
    private WorkspaceQuotaNoticeJob job;
    private long savedLimit;

    private long workspace;
    private long ownerId;
    private long adminId;
    private long memberId;
    private long unverifiedAdminId;
    private String ownerEmail;
    private String adminEmail;
    private String memberEmail;

    @BeforeEach
    void setUpNotices() {
        now.set(Instant.now());
        lines = new RedisDailyLineQuota(redis, quota, clock);
        inApp = mock(InAppNotificationService.class);
        job = newJob();
        savedLimit = owner.queryForObject("SELECT " + LIMITS + " FROM system_settings ORDER BY id LIMIT 1", Long.class);
        owner.update("UPDATE system_settings SET " + LIMITS + " = 100");

        String suffix = shortId();
        ownerEmail = "qn-owner-" + suffix + "@corp.test";
        adminEmail = "qn-admin-" + suffix + "@corp.test";
        memberEmail = "qn-member-" + suffix + "@corp.test";
        ownerId = createActivatedUser("qn-owner-" + suffix, ownerEmail, "Pass-1234!", "en", null, true);
        adminId = createActivatedUser("qn-admin-" + suffix, adminEmail, "Pass-1234!", "tr", null, true);
        memberId = createActivatedUser("qn-member-" + suffix, memberEmail, "Pass-1234!", "en", null, true);
        unverifiedAdminId = createActivatedUser("qn-unv-" + suffix, "qn-unv-" + suffix + "@corp.test", "Pass-1234!",
                "en", null, false);
        workspace = provisionWorkspace(ownerId, "qn-owner-" + suffix, WorkspaceType.COMPANY, "Acme & <Co> " + suffix)
                .workspaceId();
        join(adminId, "ADMIN");
        join(memberId, "MEMBER");
        join(unverifiedAdminId, "ADMIN");
    }

    @AfterEach
    void restoreLimit() {
        owner.update("UPDATE system_settings SET " + LIMITS + " = ?", savedLimit);
        owner.update("DELETE FROM platform_owners WHERE user_id = ?", ownerId);
        createdWorkspaces.forEach(id -> redis.delete(redis.keys("faultlens:quota-*:" + id + ":*")));
        // The workspaces go before the accounts; one account may be managed by none, but keep the order of the neighbours.
    }

    @Test
    void eightyPercentIsToldOnceToOwnersAndAdminsWithAVerifiedAddress() throws Exception {
        lines.add(workspace, 79);
        job.sendDueNotices();
        assertThat(notices()).isZero();

        lines.add(workspace, 1);
        job.sendDueNotices();

        JsonNode toOwner = awaitMessageFor(ownerEmail, "80 %");
        assertThat(toOwner.at("/Subject").asText()).contains("has used 80 % of its daily log lines");
        assertThat(toOwner.at("/Text").asText()).contains("80 of 100 log lines").contains("00:00 UTC");
        assertThat(toOwner.at("/HTML").asText()).contains("Acme &amp; &lt;Co&gt;").doesNotContain("Acme & <Co>");
        JsonNode toAdmin = awaitMessageFor(adminEmail, "%80");
        assertThat(toAdmin.at("/Subject").asText()).contains("günlük log satırlarının %80'ini kullandı");
        assertThat(toAdmin.at("/Text").asText()).contains("80 / 100").contains("00:00 UTC");

        job.sendDueNotices();
        Thread.sleep(500);
        assertThat(mailsTo(ownerEmail, adminEmail)).isEqualTo(2);
        assertThat(mailsTo(memberEmail, "qn-unv-")).isZero();
        verify(inApp).notifyQuota(eq(ownerId), anyString(), anyString());
        verify(inApp).notifyQuota(eq(adminId), anyString(), anyString());
        verify(inApp).notifyQuota(eq(unverifiedAdminId), anyString(), anyString());
        verify(inApp, never()).notifyQuota(eq(memberId), anyString(), anyString());
        assertThat(notices()).isEqualTo(1);
    }

    @Test
    void aManagerWhoNeverChoseALanguageGetsTheInstallationsDefaultInTheDashboard() {
        String saved = owner.queryForObject("SELECT language FROM system_settings ORDER BY id LIMIT 1", String.class);
        try {
            owner.update("UPDATE users SET locale = NULL WHERE id = ?", adminId);
            owner.update("UPDATE system_settings SET language = 'en'");
            lines.add(workspace, 85);

            job.sendDueNotices();

            org.mockito.ArgumentCaptor<String> title = org.mockito.ArgumentCaptor.forClass(String.class);
            verify(inApp).notifyQuota(eq(adminId), title.capture(), anyString());
            assertThat(title.getValue()).isEqualTo("80 % of the daily log lines used");
        } finally {
            owner.update("UPDATE system_settings SET language = ?", saved);
        }
    }

    @Test
    void usingItAllIsToldOnceMoreAndNotAgain() throws Exception {
        lines.add(workspace, 85);
        job.sendDueNotices();
        awaitMessageFor(ownerEmail, "80 %");

        lines.add(workspace, 15);
        job.sendDueNotices();
        JsonNode full = awaitMessageFor(ownerEmail, "used up");
        assertThat(full.at("/Text").asText()).contains("refused").contains("paused").contains("100 of 100");
        assertThat(awaitMessageFor(adminEmail, "doldurdu").at("/Text").asText()).contains("reddedilir");

        job.sendDueNotices();
        Thread.sleep(500);
        assertThat(mailsTo(ownerEmail)).isEqualTo(2);
        verify(inApp, times(2)).notifyQuota(eq(ownerId), anyString(), anyString());
        assertThat(notices()).isEqualTo(2);
    }

    @Test
    void jumpingStraightToTheLimitSendsOnlyTheFullNoticeAndMarksTheEightyAsDone() throws Exception {
        lines.add(workspace, 100);

        job.sendDueNotices();
        awaitMessageFor(ownerEmail, "used up");
        job.sendDueNotices();
        Thread.sleep(500);

        assertThat(mailsTo(ownerEmail)).isEqualTo(1);
        assertThat(thresholds()).containsExactly(80, 100);
        verify(inApp, times(1)).notifyQuota(eq(ownerId), anyString(), anyString());
    }

    @Test
    void aRefusedBatchCountsTheWorkspaceAsFullAlthoughSomethingIsLeft() throws Exception {
        lines.add(workspace, 90);
        assertThat(lines.reserve(workspace, 20).accepted()).isFalse();
        assertThat(lines.exhausted(java.util.Set.of(workspace))).isEmpty();
        assertThat(lines.used(workspace).orElseThrow()).isEqualTo(90);

        job.sendDueNotices();

        JsonNode full = awaitMessageFor(ownerEmail, "used up");
        assertThat(full.at("/Text").asText()).contains("90 of 100");
        assertThat(thresholds()).containsExactly(80, 100);
    }

    @Test
    void aSuperOwnersWorkspaceIsNeverToldAnything() throws Exception {
        owner.update("INSERT INTO platform_owners (user_id) VALUES (?)", ownerId);
        lines.add(workspace, 500);

        job.sendDueNotices();
        Thread.sleep(500);

        assertThat(notices()).isZero();
        assertThat(mailsTo(ownerEmail, adminEmail)).isZero();
        verify(inApp, never()).notifyQuota(eq(ownerId), anyString(), anyString());
    }

    @Test
    void aNewUtcDayTellsAgainAndOldNoticesAreRemoved() throws Exception {
        owner.update("INSERT INTO workspace_quota_notices (workspace_id, day, threshold) "
                + "VALUES (?, CURRENT_DATE - 10, 80)", workspace);
        lines.add(workspace, 80);
        job.sendDueNotices();
        awaitMessageFor(ownerEmail, "80 %");
        clearMailpit();

        now.set(now.get().plus(Duration.ofDays(1)));
        lines.add(workspace, 80);
        job.sendDueNotices();

        awaitMessageFor(ownerEmail, "80 %");
        assertThat(owner.queryForObject("SELECT count(*) FROM workspace_quota_notices WHERE workspace_id = ? "
                + "AND day < CURRENT_DATE - 3", Long.class, workspace)).isZero();
        assertThat(notices()).isEqualTo(2);
    }

    @Test
    void twoRunsAtTheSameTimeSendOnce() throws Exception {
        lines.add(workspace, 80);
        WorkspaceQuotaNoticeJob other = newJob();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CyclicBarrier start = new CyclicBarrier(2);
        try {
            List<Future<?>> runs = List.of(
                    pool.submit(() -> { start.await(); job.sendDueNotices(); return null; }),
                    pool.submit(() -> { start.await(); other.sendDueNotices(); return null; }));
            for (Future<?> run : runs) {
                run.get();
            }
        } finally {
            pool.shutdownNow();
        }

        awaitMessageFor(ownerEmail, "80 %");
        awaitMessageFor(adminEmail, "%80");
        Thread.sleep(700);
        assertThat(mailsTo(ownerEmail, adminEmail)).isEqualTo(2);
        verify(inApp, times(1)).notifyQuota(eq(ownerId), anyString(), anyString());
        assertThat(notices()).isEqualTo(1);
    }

    private WorkspaceQuotaNoticeJob newJob() {
        return new WorkspaceQuotaNoticeJob(quota, lines, store, mailer, inApp, settings, transactionTemplate, clock);
    }

    private void join(long userId, String role) {
        owner.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, ?)",
                workspace, userId, role);
    }

    private long notices() {
        return owner.queryForObject("SELECT count(DISTINCT (day, threshold)) FROM workspace_quota_notices "
                + "WHERE workspace_id = ?", Long.class, workspace);
    }

    private List<Integer> thresholds() {
        return owner.queryForList("SELECT threshold FROM workspace_quota_notices WHERE workspace_id = ? "
                + "ORDER BY threshold", Integer.class, workspace);
    }

    /** The mails in Mailpit whose recipient starts with or is one of the given addresses or prefixes. */
    private long mailsTo(String... recipients) throws Exception {
        long count = 0;
        for (JsonNode message : listMailpitMessages()) {
            for (JsonNode to : message.at("/To")) {
                String address = to.at("/Address").asText();
                for (String recipient : recipients) {
                    if (address.equalsIgnoreCase(recipient) || address.startsWith(recipient)) {
                        count++;
                    }
                }
            }
        }
        return count;
    }
}
