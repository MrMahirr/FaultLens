package com.faultlens.api.account;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Transaction-scoped advisory locks on the username and the e-mail address an account is being made
 * with (P11 / 13, 18). Every path that creates an account with a chosen name takes them, always the
 * username first, so two requests for one name or one address take turns instead of racing on the
 * unique indexes and the Redis username reservation.
 */
final class AccountNameLocks {
    private AccountNameLocks() {
    }

    /** Locks {@code username}, then {@code email} when there is one; released at commit or rollback. */
    static void lock(JdbcTemplate jdbc, String username, String email) {
        advisoryLock(jdbc, "username:" + username);
        if (email != null) {
            advisoryLock(jdbc, "email:" + email);
        }
    }

    private static void advisoryLock(JdbcTemplate jdbc, String name) {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtext(?))::text", String.class, name);
    }
}
