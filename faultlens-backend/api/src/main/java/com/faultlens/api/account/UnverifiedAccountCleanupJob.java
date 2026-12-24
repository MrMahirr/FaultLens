package com.faultlens.api.account;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Garbage collection for self-registered accounts that were never verified within 48 hours of
 * registration (P11 / 13).
 *
 * <p>The 48h life ({@code created_at + 48h}, never extended by resends) is enforced lazily by
 * {@link PendingAccountPolicy}: an expired pending account is already treated as non-existent (and
 * deleted on touch) by sign-in, registration, resend and verification. This job only reclaims rows
 * nobody touched. {@code auth_tokens}, {@code pending_registrations},
 * and {@code user_identities} cascade on user deletion. Active accounts ({@code activated_at IS NOT
 * NULL}) and accounts belonging to any workspace are never touched.
 */
@Slf4j
@Component
public class UnverifiedAccountCleanupJob {
    private static final String DELETE_SQL = """
            DELETE FROM users u
             WHERE u.activated_at IS NULL
               AND u.created_at <= ?
               AND NOT EXISTS (
                   SELECT 1 FROM workspace_members wm WHERE wm.user_id = u.id
               )
            """;

    private final JdbcTemplate jdbc;
    private final AuthProperties properties;
    private final Clock clock;

    @Autowired
    public UnverifiedAccountCleanupJob(JdbcTemplate jdbc, AuthProperties properties) {
        this(jdbc, properties, Clock.systemUTC());
    }

    UnverifiedAccountCleanupJob(JdbcTemplate jdbc, AuthProperties properties, Clock clock) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${faultlens.auth.unverified-cleanup-interval:PT1H}")
    @Transactional
    public int cleanupExpired() {
        Instant cutoff = Instant.now(clock).minus(properties.getUnverifiedAccountTtl());
        int deleted = jdbc.update(DELETE_SQL, Timestamp.from(cutoff));
        if (deleted > 0) {
            log.info("Removed {} expired unverified account(s) older than {}", deleted, properties.getUnverifiedAccountTtl());
        }
        return deleted;
    }
}
