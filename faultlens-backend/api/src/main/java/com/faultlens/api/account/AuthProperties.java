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

    /** Non-blank together with {@link #googleClientSecret} enables Google OIDC sign-in (P11 / 15). */
    private String googleClientId = "";

    /** OAuth2 client secret paired with {@link #googleClientId}. */
    private String googleClientSecret = "";

    /**
     * Public base URL of this API used to build the Google OAuth2 callback redirect URI
     * ({@code {apiPublicUrl}/api/v1/auth/oauth2/callback/google}). Never derived from request headers.
     */
    private String apiPublicUrl = "http://localhost:3500";

    /** Optional OIDC issuer override for tests; blank uses Google's standard endpoints without startup HTTP. */
    private String googleIssuerUri = "";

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

    /** Maximum e-mail change requests per hour per account (each one mails the old and the new address). */
    private long emailChangeRateLimitPerHourPerUser = 5;

    /** Maximum OAuth2 authorize requests per hour per client IP (/64 for IPv6). */
    private long oauthAuthorizeRateLimitPerHourPerIp = 30;

    /** Maximum staff accounts one workspace manager may create per hour (P11 / 18). */
    private long staffCreateRateLimitPerHourPerActor = 30;

    /** Maximum staff accounts created in one workspace per hour, whoever creates them. */
    private long staffCreateRateLimitPerHourPerWorkspace = 100;

    /** Maximum staff password resets one workspace manager may make per hour. */
    private long memberPasswordResetRateLimitPerHourPerActor = 20;

    /** Maximum staff password resets in one workspace per hour, whoever makes them. */
    private long memberPasswordResetRateLimitPerHourPerWorkspace = 50;

    /** Maximum invitation mails (new and sent again) one workspace may send per day (P11 / 19). */
    private long invitationRateLimitPerDayPerWorkspace = 50;

    /** Maximum invitation mails per day to one address, whichever workspaces send them. */
    private long invitationRateLimitPerDayPerEmail = 5;

    /** Maximum uses of an invitation link (preview, accept, register) per hour per client IP (/64 for IPv6). */
    private long invitationRateLimitPerHourPerIp = 60;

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
        return googleClientId != null && !googleClientId.isBlank()
                && googleClientSecret != null && !googleClientSecret.isBlank();
    }

    /** Normalized {@link #apiPublicUrl} without trailing slash (empty when blank). */
    public String normalizedApiPublicUrl() {
        return normalizeBaseUrl(apiPublicUrl);
    }

    /** Trims a configured base URL and strips any trailing slashes. */
    public static String normalizeBaseUrl(String url) {
        if (url == null) {
            return "";
        }
        String raw = url.trim();
        while (raw.endsWith("/")) {
            raw = raw.substring(0, raw.length() - 1);
        }
        return raw;
    }
}
