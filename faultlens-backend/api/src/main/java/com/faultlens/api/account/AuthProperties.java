package com.faultlens.api.account;

import java.time.Duration;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Registration, e-mail verification, proxy trust, and auth rate-limit settings (P11 / 13).
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "faultlens.auth")
public class AuthProperties {
    /** Public self-registration switch. Kept false until P11 / 23 security sign-off. */
    private boolean registrationEnabled = false;

    /** Self-service password reset switch. Requires SMTP_HOST as well. */
    private boolean passwordResetEnabled = false;

    /** Non-blank enables Google sign-in button in /auth/config (wired in P11 / 15). */
    private String googleClientId = "";

    /**
     * Proxy IPs or CIDRs allowed to supply {@code X-Forwarded-For} (e.g. {@code 127.0.0.1/32,::1/128}).
     * Empty ignores {@code X-Forwarded-For} completely and uses the direct TCP peer address.
     */
    private List<String> trustedProxies = List.of();

    /** Maximum registration requests per hour per client IP. */
    private long registerRateLimitPerHourPerIp = 10;

    /** Maximum account e-mails (verification / already-registered) per hour per e-mail address. */
    private long mailRateLimitPerHourPerEmail = 3;

    /** Maximum account e-mails per day per e-mail address (on top of the hourly cap). */
    private long mailRateLimitPerDayPerEmail = 10;

    /** Maximum verify-email requests per hour per client IP (/64 for IPv6). */
    private long verifyRateLimitPerHourPerIp = 30;

    /** Maximum forgot-password requests per hour per client IP (/64 for IPv6). */
    private long forgotRateLimitPerHourPerIp = 10;

    /** Maximum reset-password submissions per hour per client IP (/64 for IPv6). */
    private long resetRateLimitPerHourPerIp = 30;

    /** Maximum e-mail confirmation mail requests per hour per client IP (/64 for IPv6). */
    private long emailConfirmRateLimitPerHourPerIp = 10;

    /**
     * Secret pepper for the HMAC pseudonyms of e-mail addresses and usernames kept in Redis
     * (see IdentityHasher). Blank: derived from JWT_SECRET.
     */
    private String identityPepper = "";

    /** Wrong passwords tolerated per verification token before the token is burned. */
    private int verifyMaxAttemptsPerToken = 5;

    /** Failed submissions tolerated per password-reset token before the token is burned. */
    private int resetMaxAttemptsPerToken = 5;

    /** Unverified accounts older than this are deleted by the cleanup job, freeing username and e-mail. */
    private Duration unverifiedAccountTtl = Duration.ofHours(48);

    public boolean isGoogleEnabled() {
        return googleClientId != null && !googleClientId.isBlank();
    }
}
