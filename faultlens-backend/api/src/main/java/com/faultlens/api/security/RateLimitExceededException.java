package com.faultlens.api.security;

import com.faultlens.common.exception.FaultLensException;

/** Request exceeded a per-user/project rate limit; answered with 429 and {@code Retry-After}. */
public class RateLimitExceededException extends FaultLensException {
    private final long retryAfterSeconds;

    public RateLimitExceededException(long retryAfterSeconds, String message) {
        super(message, "RATE_LIMITED");
        this.retryAfterSeconds = Math.max(1L, retryAfterSeconds);
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
