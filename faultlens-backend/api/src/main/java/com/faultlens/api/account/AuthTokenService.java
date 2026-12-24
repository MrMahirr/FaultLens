package com.faultlens.api.account;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Single-use, time-limited tokens persisted in {@code auth_tokens} as SHA-256 hashes (P11 / A5).
 *
 * <p>Raw tokens are 32 random bytes (256 bits) encoded as URL-safe Base64 without padding. Only the
 * 64-character lowercase hex SHA-256 digest is written to PostgreSQL, and lookups match directly on
 * {@code token_hash}. Consumption runs a single atomic {@code UPDATE ... WHERE used_at IS NULL AND
 * expires_at > ? RETURNING user_id}, so concurrent submissions cannot use the same token twice.
 */
@Service
public class AuthTokenService {
    private static final int TOKEN_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    public enum TokenType {
        EMAIL_VERIFY(Duration.ofHours(24)),
        EMAIL_CONFIRM(Duration.ofHours(24)),
        EMAIL_CHANGE(Duration.ofHours(24)),
        /** The "this wasn't me" link of the notice sent to the old address of a pending change. */
        EMAIL_CHANGE_CANCEL(Duration.ofHours(24)),
        PASSWORD_RESET(Duration.ofMinutes(30)),
        ACCOUNT_DELETE(Duration.ofMinutes(30));

        private final Duration ttl;

        TokenType(Duration ttl) {
            this.ttl = ttl;
        }

        public Duration ttl() {
            return ttl;
        }
    }

    public enum ConsumeStatus {
        CONSUMED,
        VALID,
        EXPIRED,
        ALREADY_USED,
        NOT_FOUND
    }

    public record ConsumeResult(ConsumeStatus status, Long userId) {
        public boolean isConsumed() {
            return status == ConsumeStatus.CONSUMED && userId != null;
        }
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;

    @Autowired
    public AuthTokenService(JdbcTemplate jdbc) {
        this(jdbc, Clock.systemUTC());
    }

    AuthTokenService(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * Issues a new single-use token of {@code type} for {@code userId}, locking the owning user
     * row {@code FOR UPDATE} so concurrent resends are serialized and can never leave two unused
     * tokens active simultaneously. Returns the raw token (never stored or logged).
     */
    @Transactional
    public String issue(long userId, TokenType type) {
        return issue(userId, type, null);
    }

    /**
     * As {@link #issue(long, TokenType)} but the token never outlives {@code notAfter}: the expiry
     * is {@code min(now + type TTL, notAfter)}. Used so a verification link can never be valid
     * longer than the pending account it belongs to ({@code created_at + 48h}).
     */
    @Transactional
    public String issue(long userId, TokenType type, Instant notAfter) {
        return issue(userId, type, notAfter, null);
    }

    /**
     * As {@link #issue(long, TokenType, Instant)} and additionally binds the token to
     * {@code boundHash} (a keyed hash of the address it is mailed to) so it only works while the
     * account still has that address; see {@link #boundHash}.
     */
    @Transactional
    public String issue(long userId, TokenType type, Instant notAfter, String boundHash) {
        jdbc.query("SELECT id FROM users WHERE id = ? FOR UPDATE", (rs, row) -> rs.getLong("id"), userId);
        Instant now = Instant.now(clock);
        jdbc.update(
                "UPDATE auth_tokens SET used_at = ? WHERE user_id = ? AND type = ? AND used_at IS NULL",
                Timestamp.from(now), userId, type.name());

        String rawToken = newRawToken();
        String tokenHash = hash(rawToken);
        Instant expiresAt = now.plus(type.ttl());
        if (notAfter != null && notAfter.isBefore(expiresAt)) {
            expiresAt = notAfter;
        }

        jdbc.update(
                "INSERT INTO auth_tokens (user_id, type, token_hash, expires_at, bound_hash) "
                        + "VALUES (?, ?, ?, ?, ?)",
                userId, type.name(), tokenHash, Timestamp.from(expiresAt), boundHash);
        return rawToken;
    }

    /**
     * Inspects {@code token} without consuming it so callers can verify additional factors (such
     * as the account password during e-mail verification) before burning the single-use token.
     */
    @Transactional(readOnly = true)
    public ConsumeResult inspect(String token, TokenType type) {
        if (token == null || token.isBlank()) {
            return new ConsumeResult(ConsumeStatus.NOT_FOUND, null);
        }
        String tokenHash = hash(token.trim());
        Instant now = Instant.now(clock);
        List<ConsumeResult> rows = jdbc.query(
                "SELECT user_id, expires_at, used_at FROM auth_tokens WHERE token_hash = ? AND type = ?",
                (rs, row) -> {
                    long userId = rs.getLong("user_id");
                    Timestamp usedAt = rs.getTimestamp("used_at");
                    if (usedAt != null) {
                        return new ConsumeResult(ConsumeStatus.ALREADY_USED, userId);
                    }
                    Timestamp expiresAt = rs.getTimestamp("expires_at");
                    if (expiresAt == null || !expiresAt.toInstant().isAfter(now)) {
                        return new ConsumeResult(ConsumeStatus.EXPIRED, userId);
                    }
                    return new ConsumeResult(ConsumeStatus.VALID, userId);
                },
                tokenHash, type.name());
        return rows.isEmpty() ? new ConsumeResult(ConsumeStatus.NOT_FOUND, null) : rows.getFirst();
    }

    /**
     * Reserves one password attempt against {@code token} BEFORE the (slow) password check, in one
     * atomic conditional UPDATE: a burst of parallel guesses cannot all slip through, because only
     * the first {@code maxAttempts} reservations succeed and every other request is refused
     * without any BCrypt work. A correct password within the limit still verifies (the token is
     * consumed, so the used-up reservation does not matter).
     *
     * @return the number of attempts used including this one, or empty when the token is unknown,
     *         used, expired or out of attempts
     */
    @Transactional
    public OptionalInt reserveAttempt(String token, TokenType type, int maxAttempts) {
        if (token == null || token.isBlank()) {
            return OptionalInt.empty();
        }
        Instant now = Instant.now(clock);
        List<Integer> rows = jdbc.query(
                "UPDATE auth_tokens SET failed_attempts = failed_attempts + 1 "
                        + "WHERE token_hash = ? AND type = ? AND used_at IS NULL AND expires_at > ? "
                        + "AND failed_attempts < ? RETURNING failed_attempts",
                (rs, row) -> rs.getInt(1),
                hash(token.trim()), type.name(), Timestamp.from(now), maxAttempts);
        return rows.isEmpty() ? OptionalInt.empty() : OptionalInt.of(rows.getFirst());
    }

    /** The binding stored with {@code token} (see {@link #issue(long, TokenType, Instant, String)}), if any. */
    @Transactional(readOnly = true)
    public Optional<String> boundHash(String token, TokenType type) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        List<String> rows = jdbc.query(
                "SELECT bound_hash FROM auth_tokens WHERE token_hash = ? AND type = ?",
                (rs, row) -> rs.getString(1), hash(token.trim()), type.name());
        return rows.isEmpty() ? Optional.empty() : Optional.ofNullable(rows.getFirst());
    }

    /** Burns {@code token} (marks it used) so a new link is required. Idempotent. */
    @Transactional
    public void burn(String token, TokenType type) {
        if (token == null || token.isBlank()) {
            return;
        }
        jdbc.update("UPDATE auth_tokens SET used_at = ? WHERE token_hash = ? AND type = ? AND used_at IS NULL",
                Timestamp.from(Instant.now(clock)), hash(token.trim()), type.name());
    }

    /**
     * Burns every currently open (unused) token of the given {@code types} belonging to
     * {@code userId} (used on password change, admin password reset, and e-mail change).
     */
    @Transactional
    public void burnOpenTokens(long userId, TokenType... types) {
        if (types == null || types.length == 0) {
            return;
        }
        Timestamp nowTs = Timestamp.from(Instant.now(clock));
        for (TokenType type : types) {
            jdbc.update(
                    "UPDATE auth_tokens SET used_at = ? WHERE user_id = ? AND type = ? AND used_at IS NULL",
                    nowTs, userId, type.name());
        }
    }

    /**
     * Atomically consumes {@code token} for {@code type}, returning its owning user id when valid,
     * unused, and unexpired.
     */
    @Transactional
    public Optional<Long> consume(String token, TokenType type) {
        ConsumeResult result = consumeDetailed(token, type);
        return result.isConsumed() ? Optional.of(result.userId()) : Optional.empty();
    }

    /**
     * Atomically consumes {@code token} for {@code type}, distinguishing expired and already-used
     * tokens so verification screens can show an actionable state without weakening security
     * (only a holder of the 256-bit token can hit the stored hash).
     */
    @Transactional
    public ConsumeResult consumeDetailed(String token, TokenType type) {
        if (token == null || token.isBlank()) {
            return new ConsumeResult(ConsumeStatus.NOT_FOUND, null);
        }
        String tokenHash = hash(token.trim());
        Instant now = Instant.now(clock);
        Timestamp nowTs = Timestamp.from(now);

        List<Long> consumed = jdbc.query(
                "UPDATE auth_tokens SET used_at = ? "
                        + "WHERE token_hash = ? AND type = ? AND used_at IS NULL AND expires_at > ? "
                        + "RETURNING user_id",
                (rs, row) -> rs.getLong("user_id"),
                nowTs, tokenHash, type.name(), nowTs);
        if (!consumed.isEmpty()) {
            return new ConsumeResult(ConsumeStatus.CONSUMED, consumed.getFirst());
        }

        List<ConsumeResult> existing = jdbc.query(
                "SELECT user_id, expires_at, used_at FROM auth_tokens WHERE token_hash = ? AND type = ?",
                (rs, row) -> {
                    long userId = rs.getLong("user_id");
                    Timestamp usedAt = rs.getTimestamp("used_at");
                    if (usedAt != null) {
                        return new ConsumeResult(ConsumeStatus.ALREADY_USED, userId);
                    }
                    Timestamp expiresAt = rs.getTimestamp("expires_at");
                    if (expiresAt != null && !expiresAt.toInstant().isAfter(now)) {
                        return new ConsumeResult(ConsumeStatus.EXPIRED, userId);
                    }
                    return new ConsumeResult(ConsumeStatus.NOT_FOUND, null);
                },
                tokenHash, type.name());

        return existing.isEmpty() ? new ConsumeResult(ConsumeStatus.NOT_FOUND, null) : existing.getFirst();
    }

    /** 32 random bytes as URL-safe Base64 without padding (43 characters); to be stored only as {@link #hash}. */
    public static String newRawToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** The SHA-256 of a raw token in lower-case hex: the only form in which a token is stored or looked up. */
    public static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
