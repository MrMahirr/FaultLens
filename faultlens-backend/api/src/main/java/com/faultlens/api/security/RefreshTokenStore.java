package com.faultlens.api.security;

import com.faultlens.api.exception.ServiceUnavailableException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Opaque, single-use refresh tokens kept in Redis (P07).
 *
 * <p>The browser holds the raw token in an HttpOnly cookie; Redis holds only its SHA-256, mapped
 * to the user id (ids survive a username change). Every refresh consumes the token atomically
 * ({@code GETDEL}) and issues a new one, so a stolen token works at most once and the legitimate
 * client notices (its next refresh fails). Each user also has a set of live token hashes so a
 * password change or reset can end every session.
 *
 * <p>Without Redis no refresh token is issued: the user keeps the 15-minute access token and logs
 * in again afterwards.
 */
@Slf4j
@Component
public class RefreshTokenStore {
    static final String TOKEN_PREFIX = "faultlens:refresh:";
    static final String USER_PREFIX = "faultlens:refresh-user:";
    static final String EPOCH_PREFIX = "faultlens:refresh-epoch:";
    private static final int TOKEN_BYTES = 32;

    private final StringRedisTemplate redis;
    private final Duration ttl;
    private final SecureRandom random = new SecureRandom();

    public RefreshTokenStore(StringRedisTemplate redis,
                             @Value("${faultlens.auth.refresh-ttl:P7D}") Duration ttl) {
        this.redis = redis;
        this.ttl = ttl;
    }

    public Duration ttl() {
        return ttl;
    }

    /** A refresh token consumed by {@link #consumeSession}: the user and the epoch it was issued under. */
    public record ConsumedSession(long userId, long epoch) {
    }

    /** A new refresh token for the user, or empty when Redis is unavailable. */
    public Optional<String> issue(long userId) {
        try {
            return issue(userId, currentEpoch(userId));
        } catch (RuntimeException ex) {
            log.warn("Refresh tokens unavailable (Redis); the session ends with its access token", ex);
            return Optional.empty();
        }
    }

    /**
     * A new refresh token bound to {@code epoch}. A rotation passes the epoch of the token it
     * consumed, so a revocation that lands between the consume and this call leaves the new token
     * stale (it fails its next refresh) instead of resurrecting the session.
     */
    public Optional<String> issue(long userId, long epoch) {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String hash = hash(token);
        try {
            redis.opsForValue().set(TOKEN_PREFIX + hash, userId + ":" + epoch, ttl);
            String userKey = USER_PREFIX + userId;
            redis.opsForSet().add(userKey, hash);
            redis.expire(userKey, ttl);
            // Keep the epoch key alive for as long as any token issued under it can be.
            redis.expire(EPOCH_PREFIX + userId, ttl.multipliedBy(2));
            return Optional.of(token);
        } catch (RuntimeException ex) {
            log.warn("Refresh tokens unavailable (Redis); the session ends with its access token", ex);
            return Optional.empty();
        }
    }

    /** Consumes the token: the owning user id if it was live, empty otherwise (single use). */
    public Optional<Long> consume(String token) {
        return consumeSession(token).map(ConsumedSession::userId);
    }

    /**
     * Consumes the token (single use) and returns its user and epoch, or empty when it is unknown,
     * used, or issued before the user's last revocation.
     */
    public Optional<ConsumedSession> consumeSession(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String hash = hash(token);
        try {
            String stored = redis.opsForValue().getAndDelete(TOKEN_PREFIX + hash);
            if (stored == null) {
                return Optional.empty();
            }
            ConsumedSession session = parse(stored);
            redis.opsForSet().remove(USER_PREFIX + session.userId(), hash);
            if (session.epoch() != currentEpoch(session.userId())) {
                return Optional.empty();
            }
            return Optional.of(session);
        } catch (RuntimeException ex) {
            log.warn("Refresh tokens unavailable (Redis); refresh rejected", ex);
            return Optional.empty();
        }
    }

    /** Ends one session (logout). */
    public void revoke(String token) {
        consume(token);
    }

    /** Ends every session of the user (password change/reset, account deletion). */
    public void revokeAll(long userId) {
        try {
            bumpEpochAndClear(userId);
        } catch (RuntimeException ex) {
            log.warn("Could not revoke the refresh tokens of user {} (Redis)", userId, ex);
        }
    }

    /**
     * Ends every session of the user, failing closed with {@link ServiceUnavailableException} (503)
     * when Redis is unreachable so an enclosing database transaction rolls back rather than
     * changing a password while existing sessions remain live.
     */
    public void revokeAllStrict(long userId) {
        try {
            bumpEpochAndClear(userId);
        } catch (RuntimeException ex) {
            log.error("Could not revoke refresh tokens of user {} (Redis); failing closed", userId, ex);
            throw new ServiceUnavailableException(
                    "Session service is temporarily unavailable; please try again",
                    "SERVICE_UNAVAILABLE", ex);
        }
    }

    /**
     * Revocation = bump the user's session epoch (one atomic INCR). Tokens carry the epoch they
     * were issued under and are only honoured while it is current, so a refresh racing a
     * revocation can never leave a live session behind; the set cleanup afterwards is housekeeping.
     */
    private void bumpEpochAndClear(long userId) {
        String epochKey = EPOCH_PREFIX + userId;
        redis.opsForValue().increment(epochKey);
        redis.expire(epochKey, ttl.multipliedBy(2));
        String userKey = USER_PREFIX + userId;
        Set<String> hashes = redis.opsForSet().members(userKey);
        if (hashes != null && !hashes.isEmpty()) {
            redis.delete(hashes.stream().map(h -> TOKEN_PREFIX + h).toList());
        }
        redis.delete(userKey);
    }

    /**
     * Reads the user's current session epoch from Redis, failing closed (empty) when Redis is
     * unreachable or the stored value cannot be parsed. Returns {@code 0} when no revocation has
     * occurred yet.
     */
    public OptionalLong readEpoch(long userId) {
        try {
            return OptionalLong.of(currentEpoch(userId));
        } catch (RuntimeException ex) {
            log.warn("Session epoch unavailable for user {} (Redis)", userId, ex);
            return OptionalLong.empty();
        }
    }

    private long currentEpoch(long userId) {
        String value = redis.opsForValue().get(EPOCH_PREFIX + userId);
        return value == null ? 0L : Long.parseLong(value);
    }

    /** {@code userId:epoch}; a bare {@code userId} (written before epochs existed) is epoch 0. */
    private static ConsumedSession parse(String stored) {
        int colon = stored.indexOf(':');
        if (colon < 0) {
            return new ConsumedSession(Long.parseLong(stored), 0L);
        }
        return new ConsumedSession(
                Long.parseLong(stored.substring(0, colon)), Long.parseLong(stored.substring(colon + 1)));
    }

    static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
