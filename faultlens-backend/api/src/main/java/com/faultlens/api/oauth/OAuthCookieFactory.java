package com.faultlens.api.oauth;

import com.faultlens.api.security.RefreshCookieFactory;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/**
 * Shared builder/reader for the short-lived {@code HttpOnly}, {@code SameSite=Lax} OAuth2 cookies
 * ({@value #STATE_COOKIE_NAME} and {@value #LINK_COOKIE_NAME}) scoped to {@value #COOKIE_PATH}.
 */
@Component
public class OAuthCookieFactory {
    public static final String COOKIE_PATH = "/api/v1/auth/oauth2";
    public static final String STATE_COOKIE_NAME = "fl_oauth_state";
    public static final String LINK_COOKIE_NAME = "fl_oauth_link";

    private final RefreshCookieFactory refreshCookies;

    public OAuthCookieFactory(RefreshCookieFactory refreshCookies) {
        this.refreshCookies = refreshCookies;
    }

    public String build(String name, String value, Duration maxAge) {
        return ResponseCookie.from(name, value)
                .httpOnly(true)
                .secure(refreshCookies.isSecure())
                .sameSite("Lax")
                .path(COOKIE_PATH)
                .maxAge(maxAge)
                .build()
                .toString();
    }

    public String clear(String name) {
        return build(name, "", Duration.ZERO);
    }

    public String clearLink() {
        return clear(LINK_COOKIE_NAME);
    }

    public String clearState() {
        return clear(STATE_COOKIE_NAME);
    }

    public static String read(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }
}
