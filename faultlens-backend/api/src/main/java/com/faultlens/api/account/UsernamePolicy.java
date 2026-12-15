package com.faultlens.api.account;

import com.faultlens.common.exception.FaultLensException;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Username format rule for new usernames and username renames (P11 / A5).
 *
 * <p>Disallows {@code @} so a username can never collide with an e-mail login identifier. Existing
 * legacy usernames that predate this rule are not rewritten; a user may keep their current username
 * when updating other profile fields, but any rename must satisfy this rule.
 */
public final class UsernamePolicy {
    public static final String PATTERN = "^[a-z0-9][a-z0-9._-]{2,49}$";
    public static final String MESSAGE =
            "Username must be 3-50 characters, start with a lowercase letter or digit, "
                    + "and contain only lowercase letters, digits, '.', '_' or '-'";

    private static final Pattern VALID = Pattern.compile(PATTERN);

    private UsernamePolicy() {
    }

    /** True if {@code username} already satisfies the normalized A5 username format. */
    public static boolean isValid(String username) {
        return username != null && VALID.matcher(username).matches();
    }

    /**
     * Trims and lower-cases {@code raw}, then validates it against {@link #PATTERN}.
     *
     * @throws FaultLensException with {@code INVALID_USERNAME} when the normalized value does not match
     */
    public static String normalizeAndValidate(String raw) {
        String normalized = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!VALID.matcher(normalized).matches()) {
            throw new FaultLensException(MESSAGE, "INVALID_USERNAME");
        }
        return normalized;
    }
}
