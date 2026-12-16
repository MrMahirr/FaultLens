package com.faultlens.api.account;

import java.time.Duration;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Short-lived Redis reservation of usernames submitted on existing-e-mail registration attempts
 * (P11 / 13 security hardening).
 *
 * <p>Without reservation, an attacker could register {@code (u1, victim@example.com)} (getting 202
 * whether or not the e-mail exists) and immediately test whether {@code u1} returns {@code 409
 * USERNAME_TAKEN} on a second registration attempt. Reserving {@code u1} until the very instant
 * a pending account created by that request would expire (registration time + 48h) makes both
 * paths indistinguishable, including when the name frees up again.
 *
 * <p>Keys and holders are peppered HMAC-SHA256 pseudonyms ({@link IdentityHasher}) of the normalized username / e-mail. Fails open when Redis is
 * unreachable so registration does not go down during a cache outage.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UsernameReservationStore {
    static final String KEY_PREFIX = "faultlens:auth:reserved-username:";

    private final StringRedisTemplate redis;
    private final IdentityHasher identityHasher;

    /**
     * Reserves {@code username} for the holder identified by {@code email} until {@code ttl} ends.
     * The value is the SHA-256 of the e-mail so the same person registering again with the same
     * e-mail can reuse their own reserved name, while anybody else gets USERNAME_TAKEN.
     */
    public void reserve(String username, String email, Duration ttl) {
        if (username == null || username.isBlank() || ttl == null || ttl.isNegative() || ttl.isZero()) {
            return;
        }
        try {
            redis.opsForValue().set(key(username), holder(email), ttl);
        } catch (RuntimeException ex) {
            log.warn("Username reservation unavailable (Redis)", ex);
        }
    }

    /** True when {@code username} is reserved by a holder other than {@code email}. */
    public boolean isReservedByOther(String username, String email) {
        if (username == null || username.isBlank()) {
            return false;
        }
        try {
            String value = redis.opsForValue().get(key(username));
            return value != null && !value.equals(holder(email));
        } catch (RuntimeException ex) {
            log.warn("Username reservation check unavailable (Redis)", ex);
            return false;
        }
    }

    /** Releases any Redis reservation for {@code username} (e.g. when a pending account is replaced). */
    public void release(String username) {
        if (username == null || username.isBlank()) {
            return;
        }
        try {
            redis.delete(key(username));
        } catch (RuntimeException ex) {
            log.warn("Username reservation release unavailable (Redis)", ex);
        }
    }

    private String holder(String email) {
        return identityHasher.pseudonym(email);
    }

    public String key(String username) {
        return KEY_PREFIX + identityHasher.pseudonym(username);
    }
}
