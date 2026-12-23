package com.faultlens.api.account;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * What every account-recovery path drops inside the caller's transaction (P11 / 23):
 * <ul>
 *   <li>any pending e-mail change ({@link PendingEmailChange}), unless this is the initial forced
 *       password change / re-issued temporary password of a new staff account that never had a
 *       confirmed address;</li>
 *   <li>any linked external identity in {@code user_identities} whose stored e-mail differs
 *       (case-insensitively) from {@code users.email} — so an intruder who once knew the password
 *       and linked their own Google account loses access when the owner recovers the account.</li>
 * </ul>
 *
 * <p>To avoid locking an account out with no way back in, identities are kept when the account has
 * neither a password nor a verified e-mail address. Callers that just set a password (password
 * reset, password change, temporary password) must flush the new hash before calling this.
 *
 * <p>Runs inside the caller's transaction while the user's row lock is held.
 */
@Component
@RequiredArgsConstructor
public class AccountRecovery {
    private final PendingEmailChange pendingEmailChange;
    private final JdbcTemplate jdbc;

    /**
     * Drops any pending e-mail change and any foreign linked identities for {@code userId}.
     * Callers must hold the user's row lock and have flushed any password update first.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void onRecovery(long userId) {
        onRecovery(userId, false);
    }

    /**
     * As {@link #onRecovery(long)}, optionally preserving an initial staff {@code pending_email}
     * (when {@code keepInitialPendingEmail} is true, only foreign identities are dropped).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void onRecovery(long userId, boolean keepInitialPendingEmail) {
        if (!keepInitialPendingEmail) {
            pendingEmailChange.discard(userId);
        }
        jdbc.update("""
                DELETE FROM user_identities ui
                 USING users u
                 WHERE ui.user_id = u.id
                   AND u.id = ?
                   AND (
                       (u.password IS NOT NULL AND btrim(u.password) <> '')
                       OR (u.email IS NOT NULL AND btrim(u.email) <> '' AND u.email_verified_at IS NOT NULL)
                   )
                   AND (
                       u.email IS NULL
                       OR ui.email IS NULL
                       OR lower(ui.email) <> lower(u.email)
                   )
                """, userId);
    }
}
