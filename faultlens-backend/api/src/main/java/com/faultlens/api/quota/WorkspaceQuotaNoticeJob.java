package com.faultlens.api.quota;

import com.faultlens.api.mail.AccountMailEvent.QuotaFigures;
import com.faultlens.api.mail.AccountMailer;
import com.faultlens.api.quota.QuotaNoticeStore.Manager;
import com.faultlens.api.service.InAppNotificationService;
import com.faultlens.api.service.SystemSettingsService;
import com.faultlens.common.tenant.DailyLineQuota;
import com.faultlens.common.tenant.DailyLineQuota.LineUsage;
import java.text.NumberFormat;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Tells the owners and admins of a workspace when it has used 80 % and when it has used up 100 % of its
 * daily lines (P11 / 22), once per UTC day and threshold: by e-mail (verified addresses, in the person's
 * language, when mail is configured) and in the open dashboards.
 *
 * <p>Each run reads the limits of all workspaces in one query and the counters in one Redis read. A
 * workspace whose request was refused for a batch that did not fit counts as full, although its counter
 * is below the limit. The notice is claimed with an insert; the instance that made the row sends, so
 * parallel instances send once. The claim and the queueing of the mails are one transaction (the mails
 * are sent after its commit); a workspace that fails is skipped and tried again by the next run.
 *
 * <p>The in-app notice reaches only the sessions open on the instance that won the claim; there is no bus
 * between instances (the mail is the reliable way, and it is sent once for the whole installation). A
 * person who never chose a language is told in the installation's default one, like in the mail.
 */
@Slf4j
@Component
public class WorkspaceQuotaNoticeJob {
    static final int WARNING = 80;
    static final int FULL = 100;
    private static final int KEEP_DAYS = 3;

    private final QuotaService quota;
    private final DailyLineQuota lines;
    private final QuotaNoticeStore store;
    private final AccountMailer mailer;
    private final InAppNotificationService inApp;
    private final SystemSettingsService settings;
    private final TransactionTemplate transaction;
    private final Clock clock;

    @Autowired
    WorkspaceQuotaNoticeJob(QuotaService quota, DailyLineQuota lines, QuotaNoticeStore store, AccountMailer mailer,
                            InAppNotificationService inApp, SystemSettingsService settings,
                            TransactionTemplate transaction) {
        this(quota, lines, store, mailer, inApp, settings, transaction, Clock.systemUTC());
    }

    public WorkspaceQuotaNoticeJob(QuotaService quota, DailyLineQuota lines, QuotaNoticeStore store,
                                   AccountMailer mailer, InAppNotificationService inApp,
                                   SystemSettingsService settings, TransactionTemplate transaction, Clock clock) {
        this.quota = quota;
        this.lines = lines;
        this.store = store;
        this.mailer = mailer;
        this.inApp = inApp;
        this.settings = settings;
        this.transaction = transaction;
        this.clock = clock;
    }

    @Scheduled(initialDelayString = "${faultlens.quota.notice-interval:PT1M}",
            fixedDelayString = "${faultlens.quota.notice-interval:PT1M}")
    public void run() {
        try {
            sendDueNotices();
        } catch (RuntimeException ex) {
            log.error("The quota notices failed (error={})", ex.getClass().getSimpleName());
        }
    }

    public void sendDueNotices() {
        LocalDate day = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        store.deleteBefore(day.minusDays(KEEP_DAYS));
        Map<Long, Long> limits = quota.dailyLineLimits();
        Map<Long, LineUsage> usage = lines.usageToday(limits.keySet());
        usage.forEach((workspaceId, used) -> {
            int threshold = thresholdOf(used, limits.get(workspaceId));
            if (threshold == 0) {
                return;
            }
            try {
                notifyWorkspace(workspaceId, day, new QuotaFigures(threshold, used.lines(), limits.get(workspaceId)));
            } catch (RuntimeException ex) {
                log.warn("The quota notice of workspace {} failed; the next run tries again (error={})",
                        workspaceId, ex.getClass().getSimpleName());
            }
        });
    }

    /** 0 below 80 %, 80 from 80 %, 100 when used up or when a request was refused today. */
    static int thresholdOf(LineUsage usage, Long limit) {
        if (limit == null) {
            return 0;
        }
        if (usage.refused() || usage.lines() >= limit) {
            return FULL;
        }
        return usage.lines() * 100 >= limit * WARNING ? WARNING : 0;
    }

    private void notifyWorkspace(long workspaceId, LocalDate day, QuotaFigures figures) {
        Notice notice = transaction.execute(status -> {
            if (figures.threshold() == FULL) {
                // Going from below 80 % to full in one step sends only the notice of the full workspace.
                store.claim(workspaceId, day, WARNING);
            }
            if (!store.claim(workspaceId, day, figures.threshold())) {
                return null;
            }
            String name = store.nameOf(workspaceId);
            List<Manager> managers = store.managersOf(workspaceId);
            if (mailer.isConfigured()) {
                managers.stream().filter(manager -> manager.email() != null)
                        .forEach(manager -> mailer.sendQuotaNotice(manager.email(), name, figures, manager.locale()));
            }
            return new Notice(name, managers);
        });
        if (notice != null) {
            String fallback = defaultLanguage();
            notice.managers().forEach(manager -> {
                String locale = manager.locale() == null || manager.locale().isBlank() ? fallback : manager.locale();
                inApp.notifyQuota(manager.userId(), title(figures, locale),
                        message(notice.workspaceName(), figures, locale));
            });
            log.info("Sent the {} % quota notice of workspace {} to {} manager(s)", figures.threshold(), workspaceId,
                    notice.managers().size());
        }
    }

    /** The installation's default language; null (so Turkish, as in the mail templates) if it cannot be read. */
    private String defaultLanguage() {
        try {
            return settings.getDefaultLanguageCode();
        } catch (RuntimeException ex) {
            log.warn("Default language unavailable for the quota notice (error={})", ex.getClass().getSimpleName());
            return null;
        }
    }

    private record Notice(String workspaceName, List<Manager> managers) {
    }

    private static boolean english(String locale) {
        return "en".equalsIgnoreCase(locale);
    }

    private static String title(QuotaFigures figures, String locale) {
        boolean full = figures.threshold() >= FULL;
        if (english(locale)) {
            return full ? "Daily log lines used up" : "80 % of the daily log lines used";
        }
        return full ? "Günlük log satırları doldu" : "Günlük log satırlarının %80'i kullanıldı";
    }

    private static String message(String workspace, QuotaFigures figures, String locale) {
        boolean en = english(locale);
        NumberFormat numbers = NumberFormat.getIntegerInstance(Locale.forLanguageTag(en ? "en" : "tr"));
        String count = numbers.format(figures.used()) + " / " + numbers.format(figures.limit());
        if (figures.threshold() >= FULL) {
            return en ? workspace + ": " + count + " lines. Log requests are refused and sources paused until 00:00 UTC."
                    : workspace + ": " + count + " satır. 00:00 UTC'ye kadar log istekleri reddedilir, kaynaklar duraklatılır.";
        }
        return en ? workspace + ": " + count + " lines used today."
                : workspace + ": bugün " + count + " satır kullanıldı.";
    }
}
