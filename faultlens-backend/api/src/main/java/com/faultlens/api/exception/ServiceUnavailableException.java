package com.faultlens.api.exception;

/**
 * Raised when a critical backing service (such as Redis during session revocation) is unavailable
 * and the operation must fail closed (HTTP 503) rather than leave security state inconsistent.
 */
public class ServiceUnavailableException extends RuntimeException {
    private final String errorCode;

    public ServiceUnavailableException(String message, String errorCode) {
        super(message);
        this.errorCode = errorCode;
    }

    public ServiceUnavailableException(String message, String errorCode, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
