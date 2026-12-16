package com.faultlens.api.exception;

/**
 * Authentication/credential failure carrying a stable domain error code (HTTP 401), e.g.
 * {@code INVALID_CREDENTIALS} when confirming the current password before linking Google.
 */
public class UnauthorizedException extends RuntimeException {
    private final String errorCode;

    public UnauthorizedException(String message, String errorCode) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
