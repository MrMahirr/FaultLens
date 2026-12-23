package com.faultlens.api.mail;

import java.net.URI;
import java.util.Locale;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/**
 * SMTP-backed {@link AccountMailer} (P11 / 14).
 *
 * <p>Shares the single {@code spring.mail.*} / {@code SMTP_*} configuration with
 * {@link com.faultlens.api.notification.EmailChannel}. Publishes {@link AccountMailEvent} instances
 * handled asynchronously AFTER transaction commit by {@link AccountMailDispatcher}.
 */
@Slf4j
@Component
public class SmtpAccountMailer implements AccountMailer {
    private static final Profiles DEV_OR_TEST = Profiles.of("dev", "local", "test");

    private final ApplicationEventPublisher eventPublisher;
    private final ObjectProvider<JavaMailSender> mailSender;
    private final String smtpHost;
    private final String appUrl;
    private final Environment environment;

    @Autowired
    public SmtpAccountMailer(
            ApplicationEventPublisher eventPublisher,
            ObjectProvider<JavaMailSender> mailSender,
            @Value("${spring.mail.host:}") String smtpHost,
            @Value("${faultlens.notifications.app-url:}") String appUrl,
            Environment environment) {
        this.eventPublisher = eventPublisher;
        this.mailSender = mailSender;
        this.smtpHost = smtpHost;
        this.appUrl = appUrl;
        this.environment = environment;
    }

    @EventListener(ApplicationReadyEvent.class)
    void warnOnStartupConfiguration() {
        if (!isConfigured()) {
            log.warn("SMTP_HOST is not configured; outbound account e-mails, public self-registration, "
                    + "and password reset are disabled");
            return;
        }
        if (environment != null && environment.acceptsProfiles(DEV_OR_TEST)) {
            return;
        }
        if (isUnsetOrLoopbackAppUrl(appUrl)) {
            log.warn("APP_URL ({}) is unset or points to localhost while SMTP is configured; "
                    + "outbound account e-mail links will not work for external users. "
                    + "Set APP_URL to your public frontend URL.",
                    appUrl == null || appUrl.isBlank() ? "<empty>" : appUrl.trim());
        }
    }

    static boolean isUnsetOrLoopbackAppUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return true;
        }
        try {
            URI uri = URI.create(raw.trim());
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return true;
            }
            String lower = host.toLowerCase(Locale.ROOT);
            return "localhost".equals(lower)
                    || lower.endsWith(".localhost")
                    || "127.0.0.1".equals(lower)
                    || "::1".equals(lower)
                    || "[::1]".equals(lower)
                    || "0.0.0.0".equals(lower);
        } catch (IllegalArgumentException ex) {
            return true;
        }
    }

    @Override
    public boolean isConfigured() {
        return smtpHost != null && !smtpHost.isBlank() && mailSender.getIfAvailable() != null;
    }

    @Override
    public void sendVerification(String email, String username, String token, String locale) {
        eventPublisher.publishEvent(AccountMailEvent.verifyEmail(email, username, token, locale));
    }

    @Override
    public void sendEmailConfirmation(String email, String username, String token, String locale) {
        eventPublisher.publishEvent(AccountMailEvent.confirmEmail(email, username, token, locale));
    }

    @Override
    public void sendEmailChanged(String oldEmail, String username, String maskedNewEmail, String locale) {
        eventPublisher.publishEvent(AccountMailEvent.emailChanged(oldEmail, username, maskedNewEmail, locale));
    }

    @Override
    public void sendEmailChange(String newEmail, String username, String token, String locale) {
        eventPublisher.publishEvent(AccountMailEvent.emailChange(newEmail, username, token, locale));
    }

    @Override
    public void sendEmailChangeRequested(
            String oldEmail, String username, String maskedNewEmail, String cancelToken, String locale) {
        eventPublisher.publishEvent(
                AccountMailEvent.emailChangeRequested(oldEmail, username, maskedNewEmail, cancelToken, locale));
    }

    @Override
    public void sendPasswordSetup(String email, String username, String token, String locale) {
        eventPublisher.publishEvent(AccountMailEvent.setPassword(email, username, token, locale));
    }

    @Override
    public void sendAccountDeleteConfirmation(String email, String username, String token, String locale) {
        eventPublisher.publishEvent(AccountMailEvent.accountDelete(email, username, token, locale));
    }

    @Override
    public void sendAccountDeleted(String formerEmail, String formerUsername, String locale) {
        eventPublisher.publishEvent(AccountMailEvent.accountDeleted(formerEmail, formerUsername, locale));
    }

    @Override
    public void sendAlreadyRegistered(String email, String username, String locale) {
        eventPublisher.publishEvent(AccountMailEvent.alreadyRegistered(email, username, locale));
    }

    @Override
    public void sendPasswordReset(String email, String username, String token, String locale) {
        eventPublisher.publishEvent(AccountMailEvent.resetPassword(email, username, token, locale));
    }

    @Override
    public void sendPasswordChanged(String email, String username, String locale) {
        eventPublisher.publishEvent(AccountMailEvent.passwordChanged(email, username, locale));
    }

    @Override
    public void sendInvitation(
            String email, String workspaceName, String inviterUsername, String token, String locale) {
        eventPublisher.publishEvent(
                AccountMailEvent.invitation(email, workspaceName, inviterUsername, token, locale));
    }

    @Override
    public void sendQuotaNotice(
            String email, String workspaceName, AccountMailEvent.QuotaFigures figures, String locale) {
        eventPublisher.publishEvent(AccountMailEvent.quotaNotice(email, workspaceName, figures, locale));
    }

    @Override
    public void sendGoogleAccountLinked(String email, String username, String maskedGoogleEmail, String locale) {
        eventPublisher.publishEvent(
                AccountMailEvent.googleAccountLinked(email, username, maskedGoogleEmail, locale));
    }
}
