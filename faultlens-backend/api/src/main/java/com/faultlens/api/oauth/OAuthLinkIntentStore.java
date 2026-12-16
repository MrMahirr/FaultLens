package com.faultlens.api.oauth;

import com.faultlens.api.exception.ServiceUnavailableException;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Single-use, 2-minute cookie-bound link intents stored in Redis to bind an authenticated
 * account-linking request ({@code POST /api/v1/account/identities/google}) to the subsequent
 * browser-initiated OAuth2 authorize redirect ({@code ?mode=link}).
 *
 * <p>The raw 32-byte random intent travels exclusively in the {@code HttpOnly}
 * {@code fl_oauth_link} cookie ({@code SameSite=Lax}, {@code Path=/api/v1/auth/oauth2}), never in
 * a URL. Redis stores only {@code sha256(intent) -> userId} for 2 minutes and consumption uses
 * atomic {@code GETDEL} so an intent can never be replayed or transferred across browsers.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OAuthLinkIntentStore {
    public static final String COOKIE_NAME = OAuthCookieFactory.LINK_COOKIE_NAME;
    public static final String COOKIE_PATH = OAuthCookieFactory.COOKIE_PATH;

    static final String KEY_PREFIX = "faultlens:oauth-link-intent:";
    static final Duration TTL = Duration.ofMinutes(2);
    private static final int TOKEN_BYTES = 32;

    private final StringRedisTemplate redis;
    private final OAuthCookieFactory oauthCookies;
    private final SecureRandom random = new SecureRandom();

    /**
     * Creates a single-use link intent bound to {@code userId}. Fails closed (503) if Redis is
     * unavailable.
     */
    public String create(long userId) {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        String intent = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        try {
            redis.opsForValue().set(KEY_PREFIX + sha256(intent), Long.toString(userId), TTL);
            return intent;
        } catch (RuntimeException ex) {
            log.warn("OAuth link intent store unavailable (Redis)", ex);
            throw new ServiceUnavailableException(
                    "OAuth account linking is temporarily unavailable; please try again",
                    OAuthErrorCodes.OAUTH_UNAVAILABLE, ex);
        }
    }

    /**
     * Atomically consumes {@code intent} via {@code GETDEL}, returning the bound user id or empty
     * when unknown/expired/already used. Fails closed with {@link OAuthRedirectException}
     * ({@code OAUTH_UNAVAILABLE}) when Redis is unreachable.
     */
    public Optional<Long> consume(String intent) {
        if (intent == null || intent.isBlank()) {
            return Optional.empty();
        }
        try {
            String stored = redis.opsForValue().getAndDelete(KEY_PREFIX + sha256(intent));
            if (stored == null || stored.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(Long.parseLong(stored));
        } catch (NumberFormatException ex) {
            return Optional.empty();
        } catch (RuntimeException ex) {
            log.warn("OAuth link intent store unavailable during authorize (Redis)", ex);
            throw new OAuthRedirectException(
                    OAuthErrorCodes.OAUTH_UNAVAILABLE, "OAuth state store unavailable", ex);
        }
    }

    public String buildCookie(String intent) {
        return oauthCookies.build(COOKIE_NAME, intent, TTL);
    }

    public String clearCookie() {
        return oauthCookies.clearLink();
    }

    public static String readCookie(HttpServletRequest request) {
        return OAuthCookieFactory.read(request, COOKIE_NAME);
    }

    static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
