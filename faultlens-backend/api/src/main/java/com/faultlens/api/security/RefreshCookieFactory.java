package com.faultlens.api.security;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/**
 * Builds the {@code HttpOnly}, {@code SameSite=Strict} refresh-token cookie shared across password
 * login, e-mail verification, password reset, logout, and Google OAuth2 sign-in.
 */
@Component
public class RefreshCookieFactory {
    public static final String COOKIE_NAME = "faultlens_refresh";
    public static final String COOKIE_PATH = "/api/v1/auth";

    private final boolean secureCookie;
    private final Duration refreshTtl;

    public RefreshCookieFactory(
            @Value("${faultlens.auth.refresh-cookie-secure:true}") boolean secureCookie,
            @Value("${faultlens.auth.refresh-ttl:P7D}") Duration refreshTtl) {
        this.secureCookie = secureCookie;
        this.refreshTtl = refreshTtl;
    }

    public String issue(String token) {
        return cookie(token, refreshTtl);
    }

    public String clear() {
        return cookie("", Duration.ZERO);
    }

    public boolean isSecure() {
        return secureCookie;
    }

    private String cookie(String value, Duration maxAge) {
        return ResponseCookie.from(COOKIE_NAME, value)
                .httpOnly(true)
                .secure(secureCookie)
                .sameSite("Strict")
                .path(COOKIE_PATH)
                .maxAge(maxAge)
                .build()
                .toString();
    }
}
