package com.faultlens.api.account;

import com.faultlens.api.model.UserAccount;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Locks a {@code users} row directly via PostgreSQL JDBC ({@code FOR NO KEY UPDATE}), bypassing any
 * JPA persistence context, and checks whether the stored password hash still matches the hash that
 * BCrypt verified outside the transaction (P11 / 23).
 *
 * <p>Shared by every flow that verifies a password with BCrypt without holding a database
 * connection or lock and then acts under a row lock ({@code AuthService.login},
 * {@code AccountIdentityService.startGoogleLink}, {@code RegistrationService.verifyEmail}, and
 * {@code AccountDeletionService.requestDeletion}), so a concurrent password reset or change
 * invalidates the in-flight operation before it can issue a session, create an OAuth link intent,
 * activate a registration, or delete the account.
 */
@Component
@RequiredArgsConstructor
public class AccountPasswordLock {
    private final JdbcTemplate jdbc;

    public enum Status {
        MATCHED,
        MISSING,
        DELETED,
        PASSWORD_CHANGED
    }

    /**
     * Outcome of locking {@code users} and comparing the fresh password hash against the one BCrypt
     * verified. {@link #user()} is populated whenever the row exists so callers can inspect
     * activation or management state before choosing their domain error.
     */
    public record CheckResult(Status status, UserAccount user) {
        public boolean matched() {
            return status == Status.MATCHED;
        }

        public boolean isMissingOrDeleted() {
            return status == Status.MISSING || status == Status.DELETED;
        }
    }

    /**
     * Locks {@code users.id = userId} with {@code FOR NO KEY UPDATE} inside the caller's active
     * transaction, re-reads the row directly from PostgreSQL, and compares {@code users.password}
     * against {@code verifiedHash}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public CheckResult lockAndVerifyHash(long userId, String verifiedHash) {
        Optional<UserAccount> found = jdbc.query("""
                SELECT id, username, email, role, password, platform_admin, must_change_password,
                       activated_at, email_verified_at, locale, managed_by_workspace_id, deleted_at
                  FROM users
                 WHERE id = ?
                   FOR NO KEY UPDATE
                """, (rs, row) -> UserAccount.builder()
                .id(rs.getLong("id"))
                .username(rs.getString("username"))
                .email(rs.getString("email"))
                .role(rs.getString("role"))
                .password(rs.getString("password"))
                .platformAdmin(rs.getBoolean("platform_admin"))
                .mustChangePassword(rs.getBoolean("must_change_password"))
                .activatedAt(toInstant(rs.getTimestamp("activated_at")))
                .emailVerifiedAt(toInstant(rs.getTimestamp("email_verified_at")))
                .locale(rs.getString("locale"))
                .managedByWorkspaceId(toLong(rs.getObject("managed_by_workspace_id")))
                .deletedAt(toInstant(rs.getTimestamp("deleted_at")))
                .build(), userId).stream().findFirst();
        if (found.isEmpty()) {
            return new CheckResult(Status.MISSING, null);
        }
        UserAccount fresh = found.get();
        if (fresh.isDeleted()) {
            return new CheckResult(Status.DELETED, fresh);
        }
        if (verifiedHash == null || verifiedHash.isBlank() || !verifiedHash.equals(fresh.getPassword())) {
            return new CheckResult(Status.PASSWORD_CHANGED, fresh);
        }
        return new CheckResult(Status.MATCHED, fresh);
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    private static Long toLong(Object value) {
        return value == null ? null : ((Number) value).longValue();
    }
}
