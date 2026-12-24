package com.faultlens.api.account;

import com.faultlens.api.account.AuthTokenService.ConsumeResult;
import com.faultlens.api.account.AuthTokenService.ConsumeStatus;
import com.faultlens.api.account.AuthTokenService.TokenType;
import com.faultlens.api.dto.AuthDtos.CancelEmailChangeResponse;
import com.faultlens.api.dto.AuthDtos.ConfirmEmailChangeResponse;
import com.faultlens.api.dto.AuthDtos.ConfirmEmailRequest;
import com.faultlens.api.dto.AuthDtos.EmailChangePreviewResponse;
import com.faultlens.api.mail.AccountMailer;
import com.faultlens.api.security.RateLimitExceededException;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.FaultLensException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Confirmation, preview and cancellation of a pending e-mail address change (P11 / 17).
 *
 * <p>{@code PUT /api/v1/auth/profile} writes only {@code users.pending_email} and sends two
 * single-use, 24-hour links, both bound via {@code bound_hash} to that address: {@code EMAIL_CHANGE}
 * to the new address and {@code EMAIL_CHANGE_CANCEL} to the old one. Only {@link #confirmEmailChange}
 * swaps {@code email}, marks it verified, burns open reset/confirm/change links and notifies the old
 * address. A link stops working as soon as the pending address is no longer the one it was sent for.
 *
 * <p>An address held only by a never-activated registration does not block a change: the
 * confirmation proves control of the address, so that registration is replaced, as a new
 * registration of the address would replace it.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EmailChangeService {
    private static final String INVALID_CHANGE_LINK = "Email change link is invalid or has already been used";

    private final AuthProperties properties;
    private final AuthTokenService tokenService;
    private final AuthRateLimiter rateLimiter;
    private final IdentityHasher identityHasher;
    private final AccountMailer mailer;
    private final PendingEmailChange pendingEmailChange;
    private final PendingAccountCleaner pendingAccountCleaner;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    /**
     * Public endpoint handler: confirms a pending e-mail change using its single-use
     * {@code EMAIL_CHANGE} token. Rate-limited per IP and per-token attempt capped.
     */
    public ConfirmEmailChangeResponse confirmEmailChange(ConfirmEmailRequest request, String clientIp) {
        rateLimiter.checkVerifyIp(clientIp);
        long targetUserId = reserveOpenToken(request.token(), TokenType.EMAIL_CHANGE);

        ConfirmOutcome outcome;
        try {
            outcome = transaction.execute(status -> confirmInTransaction(targetUserId, request.token()));
        } catch (DataIntegrityViolationException race) {
            transaction.executeWithoutResult(status -> {
                PendingState user = lockUser(targetUserId);
                if (user != null && isBoundToPendingAddress(request.token(), TokenType.EMAIL_CHANGE, user)) {
                    pendingEmailChange.discard(targetUserId);
                }
            });
            throw emailTaken();
        }

        if (outcome == ConfirmOutcome.EMAIL_TAKEN) {
            throw emailTaken();
        }
        if (outcome != ConfirmOutcome.CONFIRMED) {
            tokenService.burn(request.token(), TokenType.EMAIL_CHANGE);
            throw invalidLink();
        }
        return ConfirmEmailChangeResponse.CHANGED;
    }

    /**
     * Public endpoint handler for the "this wasn't me" link sent to the old address: drops the
     * pending change it was sent for (single use, rate-limited per IP, per-token attempt capped).
     */
    public CancelEmailChangeResponse cancelWithLink(ConfirmEmailRequest request, String clientIp) {
        rateLimiter.checkVerifyIp(clientIp);
        long targetUserId = reserveOpenToken(request.token(), TokenType.EMAIL_CHANGE_CANCEL);

        Boolean cancelled = transaction.execute(status -> {
            PendingState user = lockUser(targetUserId);
            if (user == null || !isBoundToPendingAddress(request.token(), TokenType.EMAIL_CHANGE_CANCEL, user)) {
                return false;
            }
            consumeOrThrow(request.token(), TokenType.EMAIL_CHANGE_CANCEL, targetUserId);
            pendingEmailChange.discard(targetUserId);
            return true;
        });
        if (!Boolean.TRUE.equals(cancelled)) {
            tokenService.burn(request.token(), TokenType.EMAIL_CHANGE_CANCEL);
            throw invalidLink();
        }
        return CancelEmailChangeResponse.CANCELLED;
    }

    /**
     * Public endpoint handler: names the account an {@code EMAIL_CHANGE} or
     * {@code EMAIL_CHANGE_CANCEL} link belongs to and the masked new address, without consuming the
     * link or spending one of its attempts.
     */
    public EmailChangePreviewResponse preview(ConfirmEmailRequest request, String clientIp) {
        rateLimiter.checkVerifyIp(clientIp);
        OpenToken token = requireOpenPreviewToken(request.token());
        PendingState user = readUser(token.userId());
        if (user == null || !isBoundToPendingAddress(request.token(), token.type(), user)) {
            throw invalidLink();
        }
        return new EmailChangePreviewResponse(
                user.username(), AccountMailer.maskEmail(EmailPolicy.canonical(user.pendingEmail())));
    }

    /**
     * Cancels any pending e-mail change for the authenticated user and burns its open links
     * (idempotent). A deleted account gets 401.
     */
    public void cancelPendingEmail(long userId) {
        transaction.executeWithoutResult(status -> {
            if (lockUser(userId) == null) {
                throw new BadCredentialsException("User not found");
            }
            pendingEmailChange.discard(userId);
        });
    }

    /**
     * Issues a bound {@code EMAIL_CHANGE} confirmation token for {@code newPendingEmail} and queues
     * the confirmation e-mail after commit; when {@code oldEmail} is non-blank, also issues a bound
     * {@code EMAIL_CHANGE_CANCEL} token and queues the notice to the old address. Must run inside
     * the caller's active transaction while the user row is locked.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void issueAndSendConfirmation(
            long userId, String username, String newPendingEmail, String oldEmail, String locale) {
        String boundHash = identityHasher.pseudonym(newPendingEmail);
        String rawToken = tokenService.issue(userId, TokenType.EMAIL_CHANGE, null, boundHash);
        publishEmailChangeSafely(newPendingEmail, username, rawToken, locale);
        if (oldEmail != null && !oldEmail.isBlank()) {
            String cancelToken = tokenService.issue(userId, TokenType.EMAIL_CHANGE_CANCEL, null, boundHash);
            publishEmailChangeRequestedSafely(
                    oldEmail,
                    username,
                    AccountMailer.maskEmail(newPendingEmail),
                    cancelToken,
                    locale);
        }
    }

    /**
     * Best-effort initial confirmation mail for a newly created staff account whose address was
     * stored in {@code users.pending_email} (P11 / 23). Shares the daily invitation mail budget
     * ({@link AuthRateLimiter#checkInvitationMail}: 50 per workspace and day, 5 per address and
     * day, counted together or not at all) so creating staff cannot mail strangers without bound or
     * use up an address's registration and reset mails. Skips silently when SMTP is not configured
     * or when that budget is exhausted so staff creation never fails or leaks address state; the
     * staff member can request a fresh link later from account settings.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void trySendInitialConfirmation(
            long workspaceId, long userId, String username, String pendingEmail, String locale) {
        if (pendingEmail == null || pendingEmail.isBlank() || !mailer.isConfigured()) {
            return;
        }
        try {
            rateLimiter.checkInvitationMail(workspaceId, pendingEmail);
        } catch (RateLimitExceededException ex) {
            log.info("Skipping initial staff e-mail confirmation due to invitation mail rate limit "
                            + "(workspaceId={}, recipient={})",
                    workspaceId, AccountMailer.maskEmail(pendingEmail));
            return;
        }
        issueAndSendConfirmation(userId, username, pendingEmail, null, locale);
    }

    private ConfirmOutcome confirmInTransaction(long targetUserId, String rawToken) {
        PendingState user = lockUser(targetUserId);
        if (user == null || !isBoundToPendingAddress(rawToken, TokenType.EMAIL_CHANGE, user)) {
            return ConfirmOutcome.INVALID_BURN;
        }
        String canonicalPending = EmailPolicy.canonical(user.pendingEmail());
        if (!releaseAddress(targetUserId, canonicalPending)) {
            pendingEmailChange.discard(targetUserId);
            return ConfirmOutcome.EMAIL_TAKEN;
        }
        consumeOrThrow(rawToken, TokenType.EMAIL_CHANGE, targetUserId);

        Instant now = Instant.now();
        int updated = jdbc.update(
                """
                UPDATE users
                   SET email = ?,
                       email_verified_at = ?,
                       pending_email = NULL,
                       pending_email_requested_at = NULL
                 WHERE id = ? AND deleted_at IS NULL
                """,
                canonicalPending, Timestamp.from(now), targetUserId);
        if (updated != 1) {
            return ConfirmOutcome.INVALID_BURN;
        }

        tokenService.burnOpenTokens(targetUserId, TokenType.PASSWORD_RESET, TokenType.EMAIL_CONFIRM,
                TokenType.EMAIL_CHANGE, TokenType.EMAIL_CHANGE_CANCEL);

        if (user.email() != null && !user.email().isBlank()) {
            publishEmailChangedSafely(
                    user.email(),
                    user.username(),
                    AccountMailer.maskEmail(canonicalPending),
                    user.locale());
        }
        return ConfirmOutcome.CONFIRMED;
    }

    /**
     * Makes {@code address} free for {@code userId}: false if an activated account holds it (as
     * e-mail or legacy username); never-activated registrations holding it are removed. One that was not
     * removed here was confirmed meanwhile and keeps the address, or purged meanwhile: who is left counts.
     */
    private boolean releaseAddress(long userId, String address) {
        List<Holder> holders = otherHolders(userId, address);
        if (holders.stream().anyMatch(Holder::activated)) {
            return false;
        }
        boolean allRemoved = true;
        for (Holder pending : holders) {
            allRemoved &= pendingAccountCleaner.deletePendingAndReleaseUsername(pending.id(), pending.username());
        }
        return allRemoved || otherHolders(userId, address).isEmpty();
    }

    private List<Holder> otherHolders(long userId, String address) {
        return jdbc.query(
                """
                SELECT id, username, activated_at IS NOT NULL AS activated
                  FROM users
                 WHERE id <> ?
                   AND ((email IS NOT NULL AND lower(email) = lower(?)) OR lower(username) = lower(?))
                """,
                (rs, row) -> new Holder(rs.getLong("id"), rs.getString("username"), rs.getBoolean("activated")),
                userId, address, address);
    }

    /** True while the account still waits for the very address {@code rawToken} was sent for. */
    private boolean isBoundToPendingAddress(String rawToken, TokenType type, PendingState user) {
        if (!user.activated() || user.pendingEmail() == null || user.pendingEmail().isBlank()) {
            return false;
        }
        String bound = tokenService.boundHash(rawToken, type).orElse(null);
        return bound != null && bound.equals(identityHasher.pseudonym(EmailPolicy.canonical(user.pendingEmail())));
    }

    /** The owner and type of an open confirm or cancel link, or 400 TOKEN_EXPIRED / INVALID_TOKEN. */
    private OpenToken requireOpenPreviewToken(String rawToken) {
        for (TokenType type : List.of(TokenType.EMAIL_CHANGE, TokenType.EMAIL_CHANGE_CANCEL)) {
            ConsumeResult peek = tokenService.inspect(rawToken, type);
            if (peek.status() == ConsumeStatus.VALID && peek.userId() != null) {
                return new OpenToken(peek.userId(), type);
            }
            if (peek.status() == ConsumeStatus.EXPIRED) {
                throw new FaultLensException("Email change link has expired", "TOKEN_EXPIRED");
            }
            if (peek.status() == ConsumeStatus.ALREADY_USED) {
                throw invalidLink();
            }
        }
        throw invalidLink();
    }

    /** The owner of an open (valid, unused, unexpired) token, or 400 TOKEN_EXPIRED / INVALID_TOKEN. */
    private long requireOpenToken(String rawToken, TokenType type) {
        ConsumeResult peek = tokenService.inspect(rawToken, type);
        if (peek.status() == ConsumeStatus.EXPIRED) {
            throw new FaultLensException("Email change link has expired", "TOKEN_EXPIRED");
        }
        if (peek.status() != ConsumeStatus.VALID || peek.userId() == null) {
            throw invalidLink();
        }
        return peek.userId();
    }

    /** As {@link #requireOpenToken}, and spends one of the token's attempts. */
    private long reserveOpenToken(String rawToken, TokenType type) {
        long userId = requireOpenToken(rawToken, type);
        if (tokenService.reserveAttempt(rawToken, type, properties.getVerifyMaxAttemptsPerToken()).isEmpty()) {
            throw invalidLink();
        }
        return userId;
    }

    private void consumeOrThrow(String rawToken, TokenType type, long userId) {
        ConsumeResult consumed = tokenService.consumeDetailed(rawToken, type);
        if (consumed.status() == ConsumeStatus.EXPIRED) {
            throw new FaultLensException("Email change link has expired", "TOKEN_EXPIRED");
        }
        if (!consumed.isConsumed() || !Long.valueOf(userId).equals(consumed.userId())) {
            throw invalidLink();
        }
    }

    /** The live account under a row lock, or null when it is gone or deleted. */
    private PendingState lockUser(long userId) {
        return findUser(userId, " FOR UPDATE");
    }

    private PendingState readUser(long userId) {
        return findUser(userId, "");
    }

    private PendingState findUser(long userId, String lock) {
        List<PendingState> found = jdbc.query(
                "SELECT username, email, pending_email, locale, activated_at FROM users "
                        + "WHERE id = ? AND deleted_at IS NULL" + lock,
                (rs, row) -> new PendingState(
                        rs.getString("username"),
                        rs.getString("email"),
                        rs.getString("pending_email"),
                        rs.getString("locale"),
                        rs.getTimestamp("activated_at") != null),
                userId);
        return found.isEmpty() ? null : found.getFirst();
    }

    private void publishEmailChangedSafely(
            String oldEmail, String username, String maskedNewEmail, String locale) {
        try {
            mailer.sendEmailChanged(oldEmail, username, maskedNewEmail, locale);
        } catch (RuntimeException ex) {
            log.error("Failed to queue e-mail changed notification (recipient={}, error={})",
                    AccountMailer.maskEmail(oldEmail), ex.getClass().getSimpleName());
        }
    }

    private void publishEmailChangeSafely(String newEmail, String username, String rawToken, String locale) {
        try {
            mailer.sendEmailChange(newEmail, username, rawToken, locale);
        } catch (RuntimeException ex) {
            log.error("Failed to queue e-mail change confirmation (recipient={}, error={})",
                    AccountMailer.maskEmail(newEmail), ex.getClass().getSimpleName());
        }
    }

    private void publishEmailChangeRequestedSafely(
            String oldEmail, String username, String maskedNewEmail, String cancelToken, String locale) {
        try {
            mailer.sendEmailChangeRequested(oldEmail, username, maskedNewEmail, cancelToken, locale);
        } catch (RuntimeException ex) {
            log.error("Failed to queue e-mail change requested notification (recipient={}, error={})",
                    AccountMailer.maskEmail(oldEmail), ex.getClass().getSimpleName());
        }
    }

    private static FaultLensException invalidLink() {
        return new FaultLensException(INVALID_CHANGE_LINK, "INVALID_TOKEN");
    }

    private static ConflictException emailTaken() {
        return new ConflictException("Email is already in use", "EMAIL_TAKEN");
    }

    private enum ConfirmOutcome {
        CONFIRMED,
        EMAIL_TAKEN,
        INVALID_BURN
    }

    private record PendingState(String username, String email, String pendingEmail, String locale, boolean activated) {
    }

    private record OpenToken(long userId, TokenType type) {
    }

    private record Holder(long id, String username, boolean activated) {
    }
}
