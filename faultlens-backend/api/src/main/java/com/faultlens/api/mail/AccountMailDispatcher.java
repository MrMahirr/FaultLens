package com.faultlens.api.mail;

import com.faultlens.api.mail.MailTemplates.RenderedMail;
import com.faultlens.api.service.SystemSettingsService;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Listens for {@link AccountMailEvent} strictly AFTER transaction commit (with fallback execution
 * when published outside a transaction) and delivers e-mails asynchronously on a bounded executor
 * (P11 / 14).
 *
 * <p>Guarantees:
 * <ul>
 *   <li>HTTP request threads never wait for SMTP or template rendering (constant timing).</li>
 *   <li>Queue overflow drops the mail, increments {@code faultlens.mail.dropped}, and logs a warning
 *       without blocking the request.</li>
 *   <li>Failures never log raw e-mail addresses, tokens, or SMTP error messages (which may echo the
 *       recipient address); only the mail kind, masked address, and exception class are logged.</li>
 * </ul>
 */
@Slf4j
@Component
public class AccountMailDispatcher {
    static final String METRIC_SENT = "faultlens.mail.sent";
    static final String METRIC_FAILED = "faultlens.mail.failed";
    static final String METRIC_DROPPED = "faultlens.mail.dropped";

    private final AccountMailExecutor mailExecutor;
    private final ObjectProvider<JavaMailSender> mailSender;
    private final MailTemplates templates;
    private final SystemSettingsService systemSettings;
    private final MeterRegistry meterRegistry;
    private final String smtpHost;
    private final String from;

    public AccountMailDispatcher(
            AccountMailExecutor mailExecutor,
            ObjectProvider<JavaMailSender> mailSender,
            MailTemplates templates,
            SystemSettingsService systemSettings,
            MeterRegistry meterRegistry,
            @Value("${spring.mail.host:}") String smtpHost,
            @Value("${faultlens.notifications.mail-from:FaultLens <faultlens@localhost>}") String from) {
        this.mailExecutor = mailExecutor;
        this.mailSender = mailSender;
        this.templates = templates;
        this.systemSettings = systemSettings;
        this.meterRegistry = meterRegistry;
        this.smtpHost = smtpHost;
        this.from = from;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAccountMail(AccountMailEvent event) {
        if (event == null || event.email() == null || event.email().isBlank()) {
            return;
        }
        try {
            mailExecutor.submit(() -> deliver(event));
        } catch (TaskRejectedException ex) {
            meterRegistry.counter(METRIC_DROPPED, "kind", event.kind().metricTag()).increment();
            log.warn("Account mail queue full; dropped e-mail (kind={}, recipient={})",
                    event.kind(), AccountMailer.maskEmail(event.email()));
        }
    }

    public void deliver(AccountMailEvent event) {
        JavaMailSender sender = mailSender.getIfAvailable();
        if (smtpHost == null || smtpHost.isBlank() || sender == null) {
            log.warn("Account e-mail skipped: SMTP is not configured (kind={}, recipient={})",
                    event.kind(), AccountMailer.maskEmail(event.email()));
            return;
        }
        try {
            String locale = languageOf(event);
            RenderedMail rendered = render(event, locale);
            MimeMessage message = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
            helper.setFrom(from);
            helper.setTo(event.email());
            helper.setSubject(rendered.subject());
            helper.setText(rendered.text(), rendered.html());
            sender.send(message);
            meterRegistry.counter(METRIC_SENT, "kind", event.kind().metricTag()).increment();
            log.info("Sent account e-mail (kind={}, recipient={}, locale={})",
                    event.kind(), AccountMailer.maskEmail(event.email()), MailTemplates.normalizeLocale(locale));
        } catch (Exception ex) {
            meterRegistry.counter(METRIC_FAILED, "kind", event.kind().metricTag()).increment();
            // Never log raw recipient address, token, or ex.getMessage() (SMTP responses may echo recipient).
            log.error("Failed to send account e-mail (kind={}, recipient={}, error={})",
                    event.kind(), AccountMailer.maskEmail(event.email()), ex.getClass().getSimpleName());
        }
    }

    /**
     * The language the mail is written in: the recipient's own when they chose one, otherwise the
     * installation's default language (a recipient who never chose gets the same language the
     * interface shows them). If the setting cannot be read the template default applies, so a
     * database hiccup never costs the mail.
     */
    private String languageOf(AccountMailEvent event) {
        if (event.locale() != null && !event.locale().isBlank()) {
            return event.locale();
        }
        try {
            return systemSettings.getDefaultLanguageCode();
        } catch (RuntimeException ex) {
            log.warn("Default language unavailable for account e-mail (kind={}, error={})",
                    event.kind(), ex.getClass().getSimpleName());
            return null;
        }
    }

    private RenderedMail render(AccountMailEvent event, String locale) {
        return switch (event.kind()) {
            case VERIFY_EMAIL -> templates.verifyEmail(event.username(), event.token(), locale);
            case CONFIRM_EMAIL -> templates.confirmEmail(event.username(), event.token(), locale);
            case EMAIL_CHANGE -> templates.emailChange(event.username(), event.token(), locale);
            case EMAIL_CHANGE_REQUESTED -> templates.emailChangeRequested(
                    event.username(), event.maskedNewEmail(), event.token(), locale);
            case ALREADY_REGISTERED -> templates.alreadyRegistered(event.username(), locale);
            case RESET_PASSWORD -> templates.resetPassword(event.username(), event.token(), locale);
            case SET_PASSWORD -> templates.setPassword(event.username(), event.token(), locale);
            case PASSWORD_CHANGED -> templates.passwordChanged(event.username(), locale);
            case EMAIL_CHANGED -> templates.emailChanged(event.username(), event.maskedNewEmail(), locale);
            case ACCOUNT_DELETE -> templates.accountDelete(event.username(), event.token(), locale);
            case ACCOUNT_DELETED -> templates.accountDeleted(event.username(), locale);
            case INVITATION -> templates.invitation(
                    event.workspaceName(), event.inviterUsername(), event.token(), locale);
            case QUOTA_NOTICE -> templates.quotaNotice(event.workspaceName(), event.quota(), locale);
            case GOOGLE_ACCOUNT_LINKED -> templates.googleAccountLinked(
                    event.username(), event.maskedLinkedEmail(), locale);
        };
    }
}
