package com.faultlens.common.exception;

/**
 * The operation is understood but refused for policy or account-state reasons (e.g. registration
 * disabled, unverified e-mail); mapped to 403 Forbidden with the stable {@code errorCode}.
 */
public class ForbiddenException extends FaultLensException {
    public ForbiddenException(String message, String errorCode) {
        super(message, errorCode);
    }
}
