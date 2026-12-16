package com.faultlens.api.account;

import com.faultlens.api.account.AuthTokenService.ConsumeResult;
import com.faultlens.api.account.AuthTokenService.ConsumeStatus;
import com.faultlens.api.account.AuthTokenService.TokenType;
import com.faultlens.api.dto.AuthDtos.ConfirmPasswordResetRequest;
import com.faultlens.api.dto.AuthDtos.ForgotPasswordAcceptedResponse;
import com.faultlens.api.dto.AuthDtos.ForgotPasswordRequest;
import com.faultlens.api.dto.AuthDtos.ResetPasswordResponse;
import com.faultlens.api.mail.AccountMailer;
import com.faultlens.api.security.LoginAttemptLimiter;
import com.faultlens.api.security.RefreshTokenStore;
import com.faultlens.common.exception.FaultLensException;
import com.faultlens.common.exception.ForbiddenException;
import java.util.List;
import java.util.OptionalInt;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Self-service password reset flow (P11 / 14).
 *
 * <p>Security &amp; anti-enumeration rules:
 * <ul>
 *   <li>{@link #forgotPassword} always returns {@code 202} with the same body whether the e-mail is
 *       unknown, pending activation, unverified ({@code email_verified_at IS NULL}), company-managed
 *       ({@code managed_by_workspace_id IS NOT NULL}), passwordless (external-provider-only per A5),
 *       or eligible. The request executes only a read-only lookup across every branch and commits
 *       nothing; for eligible accounts it publishes {@link PasswordResetRequestedEvent}, whose
 *       asynchronous worker ({@link PasswordResetMailWorker}) issues the token in its own
 *       transaction and delivers the mail.</li>
 *   <li>Rate limits match verification resend: per-IP hourly ({@code /32} IPv4, {@code /64} IPv6)
 *       and shared per-address 3/hour + 10/day caps (HMAC-pseudonymised via {@link IdentityHasher}).</li>
 *   <li>Only activated, e-mail-verified, password-bearing accounts NOT managed by a company
 *       workspace receive a single-use {@code PASSWORD_RESET} token (30-minute TTL per A5,
 *       per-token failed attempt cap). Company-managed staff passwords are reset by their workspace
 *       administrator.</li>
 *   <li>{@link #resetPassword} enforces {@link PasswordPolicy}, re-checks eligibility, atomically
 *       consumes the token and burns any other open {@code PASSWORD_RESET} tokens, updates the
 *       password, and revokes every refresh token/session of the user fail-closed inside the
 *       transaction (Redis failure rolls back and answers 503). It clears login lockout after
 *       commit, queues an asynchronous "password changed" notification e-mail, and does not sign
 *       the user in.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PasswordResetService {
    private final AuthProperties properties;
    private final AuthTokenService tokenService;
    private final AuthRateLimiter rateLimiter;
    private final AccountMailer mailer;
    private final ApplicationEventPublisher eventPublisher;
    private final PasswordEncoder passwordEncoder;
    private final RefreshTokenStore refreshTokens;
    private final LoginAttemptLimiter loginLimiter;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public ForgotPasswordAcceptedResponse forgotPassword(ForgotPasswordRequest request, String clientIp) {
        requirePasswordResetEnabled();
        rateLimiter.checkForgotPasswordIp(clientIp);
        String email = normalizeEmail(request.email());
        rateLimiter.checkMailForEmail(email);

        // Read-only lookup on every branch (no FOR UPDATE, no write transaction, no commit) so
        // synchronous work is equal whether the address is unknown, ineligible, or eligible.
        List<ResetCandidate> candidates = jdbc.query(
                """
                SELECT id, username, email, password, locale, activated_at, email_verified_at,
                       managed_by_workspace_id
                  FROM users
                 WHERE email IS NOT NULL AND lower(email) = lower(?)
                """,
                (rs, row) -> new ResetCandidate(
                        rs.getLong("id"),
                        rs.getString("username"),
                        rs.getString("email"),
                        hasPassword(rs.getString("password")),
                        rs.getString("locale"),
                        rs.getTimestamp("activated_at") != null,
                        rs.getTimestamp("email_verified_at") != null,
                        (Long) rs.getObject("managed_by_workspace_id")),
                email);
        if (!candidates.isEmpty() && candidates.getFirst().isEligibleForSelfReset()) {
            eventPublisher.publishEvent(new PasswordResetRequestedEvent(candidates.getFirst().id()));
        }

        return ForgotPasswordAcceptedResponse.ACCEPTED;
    }

    public ResetPasswordResponse resetPassword(ConfirmPasswordResetRequest request, String clientIp) {
        requirePasswordResetEnabled();
        rateLimiter.checkResetPasswordIp(clientIp);

        ConsumeResult peek = tokenService.inspect(request.token(), TokenType.PASSWORD_RESET);
        if (peek.status() == ConsumeStatus.EXPIRED) {
            throw new FaultLensException("Password reset link has expired", "TOKEN_EXPIRED");
        }
        if (peek.status() != ConsumeStatus.VALID || peek.userId() == null) {
            throw new FaultLensException("Password reset link is invalid or has already been used", "INVALID_TOKEN");
        }

        int maxAttempts = properties.getResetMaxAttemptsPerToken();
        OptionalInt attempt = tokenService.reserveAttempt(request.token(), TokenType.PASSWORD_RESET, maxAttempts);
        if (attempt.isEmpty()) {
            throw new FaultLensException("Password reset link is invalid or has already been used", "INVALID_TOKEN");
        }

        try {
            PasswordPolicy.validate(request.newPassword());
        } catch (FaultLensException ex) {
            if (attempt.getAsInt() >= maxAttempts) {
                tokenService.burn(request.token(), TokenType.PASSWORD_RESET);
            }
            throw ex;
        }

        long targetUserId = peek.userId();
        // Hash outside the DB write lock so BCrypt CPU work never holds a row lock.
        String passwordHash = passwordEncoder.encode(request.newPassword());

        ResetTxOutcome txOutcome = transaction.execute(status -> {
            List<ResetCandidate> locked = jdbc.query(
                    """
                    SELECT id, username, email, password, locale, activated_at, email_verified_at,
                           managed_by_workspace_id
                      FROM users
                     WHERE id = ?
                       FOR UPDATE
                    """,
                    (rs, row) -> new ResetCandidate(
                            rs.getLong("id"),
                            rs.getString("username"),
                            rs.getString("email"),
                            hasPassword(rs.getString("password")),
                            rs.getString("locale"),
                            rs.getTimestamp("activated_at") != null,
                            rs.getTimestamp("email_verified_at") != null,
                            (Long) rs.getObject("managed_by_workspace_id")),
                    targetUserId);
            if (locked.isEmpty() || !locked.getFirst().isEligibleForSelfReset()) {
                // Return without throwing so we can burn the token in its own committed tx below.
                return ResetTxOutcome.ofIneligible();
            }
            ResetCandidate user = locked.getFirst();

            ConsumeResult consumed = tokenService.consumeDetailed(request.token(), TokenType.PASSWORD_RESET);
            if (consumed.status() == ConsumeStatus.EXPIRED) {
                throw new FaultLensException("Password reset link has expired", "TOKEN_EXPIRED");
            }
            if (!consumed.isConsumed() || !Long.valueOf(targetUserId).equals(consumed.userId())) {
                throw new FaultLensException(
                        "Password reset link is invalid or has already been used", "INVALID_TOKEN");
            }

            jdbc.update(
                    "UPDATE users SET password = ?, must_change_password = false WHERE id = ?",
                    passwordHash, targetUserId);
            tokenService.burnOpenTokens(targetUserId, TokenType.PASSWORD_RESET);

            // Fail closed inside the transaction: if Redis is down and sessions cannot be revoked,
            // throw 503 so the password change and token consumption roll back cleanly.
            refreshTokens.revokeAllStrict(targetUserId);

            publishPasswordChangedSafely(user.email(), user.username(), user.locale());
            return ResetTxOutcome.updated(user);
        });

        if (txOutcome == null || txOutcome.ineligible()) {
            tokenService.burn(request.token(), TokenType.PASSWORD_RESET);
            throw new FaultLensException(
                    "Password reset link is invalid or has already been used", "INVALID_TOKEN");
        }

        ResetCandidate updatedUser = txOutcome.user();
        if (updatedUser != null) {
            loginLimiter.reset(updatedUser.id(), updatedUser.username());
            loginLimiter.reset(null, updatedUser.username());
            if (updatedUser.email() != null) {
                loginLimiter.reset(null, updatedUser.email());
            }
        }
        return ResetPasswordResponse.RESET;
    }

    private void requirePasswordResetEnabled() {
        if (!properties.isPasswordResetEnabled() || !mailer.isConfigured()) {
            throw new ForbiddenException("Password reset is currently disabled", "PASSWORD_RESET_DISABLED");
        }
    }

    private void publishPasswordChangedSafely(String email, String username, String locale) {
        if (email == null || email.isBlank()) {
            return;
        }
        try {
            mailer.sendPasswordChanged(email, username, locale);
        } catch (RuntimeException ex) {
            log.error("Failed to queue password changed e-mail (recipient={}, error={})",
                    AccountMailer.maskEmail(email), ex.getClass().getSimpleName());
        }
    }

    private static boolean hasPassword(String storedHash) {
        return storedHash != null && !storedHash.isBlank();
    }

    private static String normalizeEmail(String raw) {
        return EmailPolicy.normalizeRequired(raw);
    }

    private record ResetTxOutcome(boolean ineligible, ResetCandidate user) {
        static ResetTxOutcome ofIneligible() {
            return new ResetTxOutcome(true, null);
        }

        static ResetTxOutcome updated(ResetCandidate user) {
            return new ResetTxOutcome(false, user);
        }
    }

    private record ResetCandidate(
            long id,
            String username,
            String email,
            boolean hasPassword,
            String locale,
            boolean activated,
            boolean emailVerified,
            Long managedByWorkspaceId) {
        boolean isEligibleForSelfReset() {
            return activated && emailVerified && managedByWorkspaceId == null && hasPassword;
        }
    }
}
