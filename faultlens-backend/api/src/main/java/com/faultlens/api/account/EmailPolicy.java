package com.faultlens.api.account;

import com.faultlens.common.exception.FaultLensException;
import java.util.Locale;

/**
 * The single place where an e-mail address typed by a user is normalized (P11 / 14 review).
 *
 * <p>Addresses are ASCII-only and stored trimmed and lower-cased with {@link Locale#ROOT}. Without
 * this, Unicode case folding makes different strings "equal" depending on who compares them (Java
 * {@code equalsIgnoreCase}, PostgreSQL {@code lower()} under the database locale): for example the
 * dotted capital I in {@code victim@gmaİl.com} folds to {@code i} in some of them, so such an
 * address could be mistaken for, or be used to take over, {@code victim@gmail.com}. Rejecting
 * non-ASCII characters removes the whole class; internationalised addresses are not supported.
 */
public final class EmailPolicy {
    public static final String INVALID_EMAIL = "INVALID_EMAIL";

    private EmailPolicy() {
    }

    /**
     * Normalizes a user-supplied address: {@code null} for {@code null}/blank, otherwise trimmed
     * and lower-cased.
     *
     * @throws FaultLensException {@code 400 INVALID_EMAIL} when a character is not printable ASCII
     */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c <= 0x20 || c >= 0x7F) {
                throw new FaultLensException(
                        "E-mail addresses may only contain printable ASCII characters", INVALID_EMAIL);
            }
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }

    /** As {@link #normalize(String)} but a missing address is an error (bean validation normally catches it first). */
    public static String normalizeRequired(String raw) {
        String normalized = normalize(raw);
        if (normalized == null) {
            throw new FaultLensException("E-mail address is required", INVALID_EMAIL);
        }
        return normalized;
    }

    /**
     * Lenient comparison key for an address already in the database (which may predate this policy
     * and be non-ASCII): trimmed and lower-cased, never throws.
     */
    public static String canonical(String stored) {
        if (stored == null) {
            return null;
        }
        String trimmed = stored.trim();
        return trimmed.isEmpty() ? null : trimmed.toLowerCase(Locale.ROOT);
    }

    /**
     * The address with only the first character of its local part, and its full domain
     * ({@code a***@acme.com}): enough for the person who was written to at it to tell which of their
     * addresses is meant. For logs use {@link com.faultlens.api.mail.AccountMailer#maskEmail}, which
     * hides the domain as well.
     */
    public static String maskLocalPart(String email) {
        int at = email.lastIndexOf('@');
        return at <= 0 ? "***" : email.charAt(0) + "***" + email.substring(at);
    }

    /** True when every character is printable ASCII (used to keep non-ASCII text out of e-mail look-ups). */
    public static boolean isAscii(String value) {
        if (value == null) {
            return true;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= 0x20 || c >= 0x7F) {
                return false;
            }
        }
        return true;
    }
}
