package com.faultlens.api.account;

import com.faultlens.api.account.AuthTokenService.ConsumeResult;
import com.faultlens.api.account.AuthTokenService.ConsumeStatus;
import com.faultlens.api.account.AuthTokenService.TokenType;
import com.faultlens.api.dto.AuthDtos.ConfirmEmailRequest;
import com.faultlens.api.dto.AuthDtos.ConfirmEmailResponse;
import com.faultlens.api.dto.AuthDtos.EmailConfirmationAcceptedResponse;
import com.faultlens.api.mail.AccountMailer;
import com.faultlens.common.exception.FaultLensException;
import com.faultlens.common.exception.ForbiddenException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * E-mail verification flow for already-activated accounts (P11 / 14).
 *
 * <p>Uses {@link TokenType#EMAIL_CONFIRM}, distinct from sign-up {@link TokenType#EMAIL_VERIFY},
 * so confirmation links can never trigger account activation or workspace provisioning and never
 * sign anyone in. Confirming sets {@code users.email_verified_at}, which enables self-service
 * password reset for eligible accounts.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EmailConfirmationService {
    private final AuthTokenService tokenService;
    private final AuthRateLimiter rateLimiter;
    private final IdentityHasher identityHasher;
    private final AccountMailer mailer;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    /**
     * Issues a single-use {@code EMAIL_CONFIRM} token for the authenticated user's current e-mail
     * address and dispatches the confirmation link asynchronously after commit.
     */
    public EmailConfirmationAcceptedResponse requestConfirmation(long userId, String clientIp) {
        requireMailConfigured();
        rateLimiter.checkEmailConfirmIp(clientIp);

        List<UserEmailState> initial = jdbc.query(
                "SELECT id, username, email, locale, activated_at, email_verified_at, deleted_at FROM users WHERE id = ?",
                (rs, row) -> mapState(rs),
                userId);
        if (initial.isEmpty() || initial.getFirst().deleted()) {
            throw new FaultLensException("Account not found", "USER_NOT_FOUND");
        }
        UserEmailState snapshot = initial.getFirst();
        validateRequestable(snapshot);
        rateLimiter.checkMailForEmail(snapshot.email());

        transaction.executeWithoutResult(status -> {
            List<UserEmailState> locked = jdbc.query(
                    "SELECT id, username, email, locale, activated_at, email_verified_at, deleted_at "
                            + "FROM users WHERE id = ? FOR UPDATE",
                    (rs, row) -> mapState(rs),
                    userId);
            if (locked.isEmpty() || locked.getFirst().deleted()) {
                throw new FaultLensException("Account not found", "USER_NOT_FOUND");
            }
            UserEmailState user = locked.getFirst();
            validateRequestable(user);
            String rawToken = tokenService.issue(
                    user.id(), TokenType.EMAIL_CONFIRM, null, addressBinding(user.email()));
            publishConfirmationSafely(user.email(), user.username(), rawToken, user.locale());
        });

        return EmailConfirmationAcceptedResponse.ACCEPTED;
    }

    /**
     * Confirms an activated account's e-mail address using a single-use {@code EMAIL_CONFIRM}
     * token. Works whether the caller is authenticated or not and NEVER signs anyone in.
     */
    public ConfirmEmailResponse confirmEmail(ConfirmEmailRequest request, String clientIp) {
        rateLimiter.checkVerifyIp(clientIp);

        ConsumeResult peek = tokenService.inspect(request.token(), TokenType.EMAIL_CONFIRM);
        if (peek.status() == ConsumeStatus.EXPIRED) {
            throw new FaultLensException("Confirmation link has expired", "TOKEN_EXPIRED");
        }
        if (peek.status() == ConsumeStatus.ALREADY_USED) {
            if (peek.userId() != null && isEmailAlreadyVerified(peek.userId())) {
                throw new FaultLensException("Email address is already verified", "ALREADY_VERIFIED");
            }
            throw new FaultLensException(
                    "Confirmation link is invalid or has already been used", "INVALID_TOKEN");
        }
        if (peek.status() != ConsumeStatus.VALID || peek.userId() == null) {
            throw new FaultLensException(
                    "Confirmation link is invalid or has already been used", "INVALID_TOKEN");
        }

        long targetUserId = peek.userId();
        ConfirmOutcome outcome = transaction.execute(status -> {
            List<UserEmailState> locked = jdbc.query(
                    "SELECT id, username, email, locale, activated_at, email_verified_at, deleted_at "
                            + "FROM users WHERE id = ? FOR UPDATE",
                    (rs, row) -> mapState(rs),
                    targetUserId);
            if (locked.isEmpty()) {
                return ConfirmOutcome.INVALID_BURN;
            }
            UserEmailState user = locked.getFirst();
            if (user.deleted() || !user.activated() || user.email() == null || user.email().isBlank()) {
                return ConfirmOutcome.INVALID_BURN;
            }
            if (user.emailVerified()) {
                return ConfirmOutcome.ALREADY_VERIFIED;
            }
            // The link only confirms the address it was mailed to, not whatever the account has now.
            String bound = tokenService.boundHash(request.token(), TokenType.EMAIL_CONFIRM).orElse(null);
            if (bound == null || !bound.equals(addressBinding(user.email()))) {
                return ConfirmOutcome.INVALID_BURN;
            }

            ConsumeResult consumed = tokenService.consumeDetailed(request.token(), TokenType.EMAIL_CONFIRM);
            if (consumed.status() == ConsumeStatus.EXPIRED) {
                throw new FaultLensException("Confirmation link has expired", "TOKEN_EXPIRED");
            }
            if (!consumed.isConsumed() || !Long.valueOf(targetUserId).equals(consumed.userId())) {
                throw new FaultLensException(
                        "Confirmation link is invalid or has already been used", "INVALID_TOKEN");
            }

            int updated = jdbc.update(
                    "UPDATE users SET email_verified_at = ? "
                            + "WHERE id = ? AND activated_at IS NOT NULL AND email IS NOT NULL",
                    Timestamp.from(Instant.now()), targetUserId);
            if (updated != 1) {
                throw new FaultLensException(
                        "Confirmation link is invalid or has already been used", "INVALID_TOKEN");
            }
            return ConfirmOutcome.CONFIRMED;
        });

        if (outcome == ConfirmOutcome.ALREADY_VERIFIED) {
            tokenService.burn(request.token(), TokenType.EMAIL_CONFIRM);
            throw new FaultLensException("Email address is already verified", "ALREADY_VERIFIED");
        }
        if (outcome == ConfirmOutcome.INVALID_BURN) {
            tokenService.burn(request.token(), TokenType.EMAIL_CONFIRM);
            throw new FaultLensException(
                    "Confirmation link is invalid or has already been used", "INVALID_TOKEN");
        }
        return ConfirmEmailResponse.CONFIRMED;
    }

    private void requireMailConfigured() {
        if (!mailer.isConfigured()) {
            throw new ForbiddenException(
                    "E-mail verification is currently disabled", "EMAIL_VERIFICATION_DISABLED");
        }
    }

    private static void validateRequestable(UserEmailState user) {
        if (!user.activated()) {
            throw new ForbiddenException("Account is not activated", "ACCOUNT_NOT_ACTIVATED");
        }
        if (user.email() == null || user.email().isBlank()) {
            throw new FaultLensException("Add an e-mail address to your profile first", "EMAIL_REQUIRED");
        }
        if (user.emailVerified()) {
            throw new FaultLensException("Email address is already verified", "ALREADY_VERIFIED");
        }
    }

    /** Keyed hash of the normalized address a confirmation link is bound to. */
    private String addressBinding(String email) {
        return identityHasher.pseudonym(EmailPolicy.canonical(email));
    }

    private boolean isEmailAlreadyVerified(long userId) {
        List<Boolean> rows = jdbc.query(
                "SELECT email_verified_at IS NOT NULL FROM users WHERE id = ?",
                (rs, row) -> rs.getBoolean(1),
                userId);
        return !rows.isEmpty() && rows.getFirst();
    }

    private void publishConfirmationSafely(String email, String username, String token, String locale) {
        try {
            mailer.sendEmailConfirmation(email, username, token, locale);
        } catch (RuntimeException ex) {
            log.error("Failed to queue e-mail confirmation (recipient={}, error={})",
                    AccountMailer.maskEmail(email), ex.getClass().getSimpleName());
        }
    }

    private static UserEmailState mapState(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new UserEmailState(
                rs.getLong("id"),
                rs.getString("username"),
                rs.getString("email"),
                rs.getString("locale"),
                rs.getTimestamp("activated_at") != null,
                rs.getTimestamp("email_verified_at") != null,
                rs.getTimestamp("deleted_at") != null);
    }

    private enum ConfirmOutcome {
        CONFIRMED,
        ALREADY_VERIFIED,
        INVALID_BURN
    }

    private record UserEmailState(
            long id,
            String username,
            String email,
            String locale,
            boolean activated,
            boolean emailVerified,
            boolean deleted) {
    }
}
