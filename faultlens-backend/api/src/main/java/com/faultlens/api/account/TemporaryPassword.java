package com.faultlens.api.account;

import com.faultlens.api.account.AuthTokenService.TokenType;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.security.RefreshTokenStore;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Somebody else sets an account's password: a platform administrator ({@code UserService}) or the
 * workspace that manages the account (P11 / 18). One routine for both, so they cannot drift apart.
 *
 * <p>The new password is temporary: the account must replace it at its next sign-in. Like every way of
 * taking an account back it also burns open reset and deletion links, drops a pending e-mail change
 * ({@link PendingEmailChange}) and ends every session fail-closed (503 when Redis cannot revoke them,
 * and the transaction rolls back). The password itself is never logged.
 */
@Component
@RequiredArgsConstructor
public class TemporaryPassword {
    private final UserAccountRepository repository;
    private final PasswordEncoder passwordEncoder;
    private final AuthTokenService tokenService;
    private final PendingEmailChange pendingEmailChange;
    private final RefreshTokenStore refreshTokens;

    /**
     * Checks the password policy and hashes it. Call it before the transaction: BCrypt should not hold
     * the row locks of the write.
     *
     * @throws com.faultlens.common.exception.FaultLensException {@code PASSWORD_TOO_SHORT} or {@code PASSWORD_TOO_LONG}
     */
    public String hash(String rawPassword) {
        PasswordPolicy.validate(rawPassword);
        return passwordEncoder.encode(rawPassword);
    }

    /**
     * Gives the account the hashed temporary password. The caller's transaction must hold the account's
     * row lock ({@code findByIdForUpdate}), taken in the lock order of ADR 0005.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UserAccount apply(UserAccount locked, String passwordHash) {
        locked.setPassword(passwordHash);
        locked.setMustChangePassword(true);
        // Flushed before the JDBC writes below, so the entity cannot write its stale pending address back.
        UserAccount saved = repository.saveAndFlush(locked);
        tokenService.burnOpenTokens(saved.getId(), TokenType.PASSWORD_RESET, TokenType.ACCOUNT_DELETE);
        pendingEmailChange.discard(saved.getId());
        refreshTokens.revokeAllStrict(saved.getId());
        return saved;
    }
}
