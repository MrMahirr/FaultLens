package com.faultlens.api.account;

import com.faultlens.common.exception.FaultLensException;
import java.nio.charset.StandardCharsets;

/**
 * Password length and BCrypt UTF-8 byte-limit policy (P11 / A5).
 *
 * <p>BCrypt rejects inputs over 72 UTF-8 bytes; multi-byte characters such as Turkish {@code ş},
 * {@code ğ}, {@code ü}, {@code ö}, {@code ç}, {@code ı} take 2 bytes each, so checking only
 * {@link String#length()} would let passwords through that later fail inside {@code BCryptPasswordEncoder}.
 */
public final class PasswordPolicy {
    public static final int MIN_LENGTH = 8;
    public static final int MAX_BYTES = 72;

    /**
     * Valid BCrypt cost-10 hash used when an identifier matches no account or a passwordless
     * account, or when a submitted password exceeds {@value #MAX_BYTES} UTF-8 bytes, so BCrypt
     * work still runs and timing does not distinguish unknown accounts from wrong passwords.
     */
    public static final String DUMMY_BCRYPT_HASH =
            "$2a$10$7EqJtq98hPqEX7fNZaFWoOHi6M9tN/w.0d5V0pD2X5p3V9M5mJ2uG";

    private PasswordPolicy() {
    }

    /**
     * Validates that {@code password} is at least {@value #MIN_LENGTH} characters and at most
     * {@value #MAX_BYTES} UTF-8 bytes.
     *
     * @throws FaultLensException with {@code PASSWORD_TOO_SHORT} or {@code PASSWORD_TOO_LONG}
     */
    public static void validate(String password) {
        if (password == null || password.length() < MIN_LENGTH) {
            throw new FaultLensException(
                    "Password must be at least " + MIN_LENGTH + " characters",
                    "PASSWORD_TOO_SHORT");
        }
        if (utf8ByteLength(password) > MAX_BYTES) {
            throw new FaultLensException(
                    "Password must be at most " + MAX_BYTES + " bytes",
                    "PASSWORD_TOO_LONG");
        }
    }

    public static int utf8ByteLength(String password) {
        return password == null ? 0 : password.getBytes(StandardCharsets.UTF_8).length;
    }
}
