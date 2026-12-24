package com.faultlens.api.account;

import com.faultlens.common.exception.FaultLensException;
import java.util.Locale;

/** The languages an account and its e-mails can have: {@code tr} and {@code en}. */
public final class LocalePolicy {
    private LocalePolicy() {
    }

    /**
     * The language in its stored form (trimmed, lower case).
     *
     * @throws FaultLensException {@code 400 INVALID_LOCALE} for any other language
     */
    public static String normalize(String raw) {
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if ("tr".equals(normalized) || "en".equals(normalized)) {
            return normalized;
        }
        throw new FaultLensException("Locale must be 'tr' or 'en'", "INVALID_LOCALE");
    }

    /** As {@link #normalize}, or null when none was given (the instance language then applies). */
    public static String normalizeOptional(String raw) {
        return raw == null || raw.isBlank() ? null : normalize(raw);
    }
}
