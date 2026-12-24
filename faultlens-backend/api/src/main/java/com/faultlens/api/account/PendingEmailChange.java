package com.faultlens.api.account;

import com.faultlens.api.account.AuthTokenService.TokenType;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Drops an account's pending e-mail change (P11 / 17): clears {@code users.pending_email} and burns
 * its open confirmation ({@code EMAIL_CHANGE}) and cancel ({@code EMAIL_CHANGE_CANCEL}) links.
 *
 * <p>Whoever takes an account back must also stop an address change an intruder started, or the
 * intruder's confirmation link would move the account away again after the recovery. Called by
 * password reset and password setup, password change, sign out everywhere, the administrator's
 * password reset, the cancel link of the old address and the account's own cancel.
 *
 * <p>Writes through JDBC in the caller's transaction, which must hold the user's row lock. A caller
 * that changed the {@code UserAccount} entity must flush it first: a later flush of the entity would
 * write its stale {@code pending_email} back.
 */
@Component
@RequiredArgsConstructor
public class PendingEmailChange {
    private final JdbcTemplate jdbc;
    private final AuthTokenService tokenService;

    @Transactional(propagation = Propagation.MANDATORY)
    public void discard(long userId) {
        jdbc.update("UPDATE users SET pending_email = NULL, pending_email_requested_at = NULL "
                + "WHERE id = ? AND (pending_email IS NOT NULL OR pending_email_requested_at IS NOT NULL)", userId);
        tokenService.burnOpenTokens(userId, TokenType.EMAIL_CHANGE, TokenType.EMAIL_CHANGE_CANCEL);
    }
}
