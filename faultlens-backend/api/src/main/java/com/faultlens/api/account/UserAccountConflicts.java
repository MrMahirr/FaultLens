package com.faultlens.api.account;

import com.faultlens.common.exception.ConflictException;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Maps {@code users} unique-constraint/index violations to {@link ConflictException} using the
 * database constraint or index name rather than free-text substring matching.
 */
public final class UserAccountConflicts {
    public static final String EMAIL_UNIQUE_INDEX = "idx_users_email_lower";
    public static final String USERNAME_UNIQUE_INDEX = "idx_users_username_lower";
    public static final String USERNAME_UNIQUE_CONSTRAINT = "users_username_key";

    private static final Set<String> EMAIL_CONSTRAINTS = Set.of(EMAIL_UNIQUE_INDEX);
    private static final Set<String> USERNAME_CONSTRAINTS =
            Set.of(USERNAME_UNIQUE_INDEX, USERNAME_UNIQUE_CONSTRAINT);

    /** Matches PostgreSQL error text such as {@code constraint "idx_users_email_lower"}. */
    private static final Pattern QUOTED_CONSTRAINT =
            Pattern.compile("constraint\\s+\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern IDENTIFIER_TOKEN = Pattern.compile("[a-z0-9_]+");

    private UserAccountConflicts() {
    }

    /**
     * Returns the {@link ConflictException} for a known {@code users} unique constraint/index
     * violation, or empty for any other integrity violation (check constraint, FK, NOT NULL, etc.).
     */
    public static Optional<ConflictException> toConflict(DataIntegrityViolationException ex) {
        if (ex == null) {
            return Optional.empty();
        }
        // 1. Authoritative structured constraint name from Hibernate / PostgreSQL.
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException cve) {
                String constraintName = cve.getConstraintName();
                if (constraintName != null && !constraintName.isBlank()) {
                    return mapConstraintName(constraintName);
                }
            }
        }
        // 2. Fallback when wrapped without a Hibernate ConstraintViolationException: inspect explicit
        // constraint name in PostgreSQL's `constraint "<name>"` clause first, then exact identifier tokens.
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            String message = cause.getMessage();
            if (message == null || message.isBlank()) {
                continue;
            }
            Matcher quoted = QUOTED_CONSTRAINT.matcher(message);
            if (quoted.find()) {
                return mapConstraintName(quoted.group(1));
            }
        }
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            String message = cause.getMessage();
            if (message == null || message.isBlank()) {
                continue;
            }
            Matcher token = IDENTIFIER_TOKEN.matcher(message.toLowerCase(Locale.ROOT));
            while (token.find()) {
                Optional<ConflictException> mapped = mapConstraintName(token.group());
                if (mapped.isPresent()) {
                    return mapped;
                }
            }
        }
        return Optional.empty();
    }

    private static Optional<ConflictException> mapConstraintName(String rawName) {
        String normalized = normalizeConstraintName(rawName);
        if (EMAIL_CONSTRAINTS.contains(normalized)) {
            return Optional.of(new ConflictException("Email is already in use", "EMAIL_TAKEN"));
        }
        if (USERNAME_CONSTRAINTS.contains(normalized)) {
            return Optional.of(new ConflictException("Username is already taken", "USERNAME_TAKEN"));
        }
        return Optional.empty();
    }

    private static String normalizeConstraintName(String rawName) {
        String unquoted = rawName.trim().replace("\"", "");
        int dot = unquoted.lastIndexOf('.');
        String unqualified = dot >= 0 ? unquoted.substring(dot + 1) : unquoted;
        return unqualified.toLowerCase(Locale.ROOT);
    }
}
