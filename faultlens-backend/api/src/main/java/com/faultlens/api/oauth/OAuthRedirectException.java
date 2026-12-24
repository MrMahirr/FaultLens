package com.faultlens.api.oauth;

/**
 * Runtime signal used during the OAuth2 authorize phase (e.g. Redis outage, invalid/expired link
 * intent) so {@code OAuth2GuardFilter} redirects cleanly to {@code {APP_URL}/auth/callback?error=...}.
 */
public class OAuthRedirectException extends RuntimeException {
    private final String errorCode;

    public OAuthRedirectException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public OAuthRedirectException(String errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
