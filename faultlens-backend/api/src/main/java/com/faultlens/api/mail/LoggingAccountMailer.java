package com.faultlens.api.mail;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * Minimal logging implementation of {@link AccountMailer} until Task 14 introduces SMTP + Mailpit.
 *
 * <p>Never writes raw tokens or full e-mail addresses to logs in any profile (including {@code dev}
 * and {@code local}; Task 14 Mailpit delivers real local verification links).
 */
@Slf4j
@Component
public class LoggingAccountMailer implements AccountMailer {
    private static final Profiles DEV_PROFILES = Profiles.of("dev", "local");

    private final Environment environment;
    private final String appUrl;

    public LoggingAccountMailer(
            Environment environment,
            @Value("${faultlens.notifications.app-url:http://localhost:3000}") String appUrl) {
        this.environment = environment;
        this.appUrl = appUrl == null ? "http://localhost:3000" : appUrl.replaceAll("/+$", "");
    }

    @Override
    public void sendVerification(String email, String username, String token, String locale) {
        String masked = AccountMailer.maskEmail(email);
        if (environment.acceptsProfiles(DEV_PROFILES)) {
            log.info("[DEV ONLY] Verification link for {} (locale={}): {}/verify-email#token=[MASKED]",
                    masked, locale, appUrl);
        } else {
            log.info("Queued verification e-mail for {} (locale={})", masked, locale);
        }
    }

    @Override
    public void sendAlreadyRegistered(String email, String username, String locale) {
        log.info("Queued already-registered notice for {} (locale={})", AccountMailer.maskEmail(email), locale);
    }
}
