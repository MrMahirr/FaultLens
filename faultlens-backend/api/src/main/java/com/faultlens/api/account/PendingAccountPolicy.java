package com.faultlens.api.account;

import com.faultlens.api.model.UserAccount;
import java.time.Clock;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Lifetime rule of a never-activated (pending) self-registered account (P11 / 13).
 *
 * <p>A pending account lives exactly {@code created_at + unverifiedAccountTtl} (48h). It is NOT
 * extended by resends. Past that instant it is treated as non-existent everywhere (username check,
 * registration, sign-in, resend, verification) and is deleted lazily by whichever write path
 * touches it first; {@link UnverifiedAccountCleanupJob} is only garbage collection. Because the
 * username reservation of the "already registered" path ends at the same instant (registration
 * time + 48h), the two paths can no longer be told apart by watching when a username frees up.
 */
@Component
public class PendingAccountPolicy {
    private final AuthProperties properties;
    private final Clock clock;

    @Autowired
    public PendingAccountPolicy(AuthProperties properties) {
        this(properties, Clock.systemUTC());
    }

    PendingAccountPolicy(AuthProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    /** The instant a pending account created at {@code createdAt} stops existing. */
    public Instant expiresAt(Instant createdAt) {
        return createdAt.plus(properties.getUnverifiedAccountTtl());
    }

    /** Oldest {@code created_at} of a pending account that still exists. */
    public Instant cutoff() {
        return Instant.now(clock).minus(properties.getUnverifiedAccountTtl());
    }

    /** True for a never-activated account whose 48h life is over (treated as non-existent). */
    public boolean isExpiredPending(UserAccount user) {
        return user != null
                && user.getActivatedAt() == null
                && user.getCreatedAt() != null
                && !expiresAt(user.getCreatedAt()).isAfter(Instant.now(clock));
    }
}
