package com.faultlens.api.oauth;

/**
 * Stable error codes for Google OAuth2 callbacks and guard redirects.
 */
public final class OAuthErrorCodes {
    public static final String LINK_REQUIRED = "LINK_REQUIRED";
    public static final String ACCOUNT_MANAGED = "ACCOUNT_MANAGED";
    public static final String GOOGLE_EMAIL_UNVERIFIED = "GOOGLE_EMAIL_UNVERIFIED";
    public static final String REGISTRATION_DISABLED = "REGISTRATION_DISABLED";
    public static final String ACCOUNT_DISABLED = "ACCOUNT_DISABLED";
    public static final String OAUTH_FAILED = "OAUTH_FAILED";
    public static final String OAUTH_CANCELLED = "OAUTH_CANCELLED";
    public static final String OAUTH_UNAVAILABLE = "OAUTH_UNAVAILABLE";
    public static final String RATE_LIMITED = "RATE_LIMITED";
    public static final String IDENTITY_IN_USE = "IDENTITY_IN_USE";
    public static final String IDENTITY_ALREADY_LINKED = "IDENTITY_ALREADY_LINKED";

    /** Internal Spring Security {@code OAuth2Error} code signalling a Redis/state outage. */
    static final String INTERNAL_UNAVAILABLE = "oauth_unavailable";

    private OAuthErrorCodes() {
    }

    public static String mapOutcomeError(LinkResult.Outcome outcome) {
        return switch (outcome) {
            case LINK_REQUIRED -> LINK_REQUIRED;
            case ACCOUNT_MANAGED -> ACCOUNT_MANAGED;
            case EMAIL_UNVERIFIED -> GOOGLE_EMAIL_UNVERIFIED;
            case REGISTRATION_DISABLED -> REGISTRATION_DISABLED;
            case ACCOUNT_DISABLED -> ACCOUNT_DISABLED;
            case IDENTITY_IN_USE -> IDENTITY_IN_USE;
            case IDENTITY_ALREADY_LINKED -> IDENTITY_ALREADY_LINKED;
            case LINK_EXPIRED -> OAUTH_FAILED;
            case UNAVAILABLE -> OAUTH_UNAVAILABLE;
            default -> OAUTH_FAILED;
        };
    }
}
