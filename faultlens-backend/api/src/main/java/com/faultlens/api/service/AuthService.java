package com.faultlens.api.service;

import com.faultlens.api.account.AccountPasswordLock;
import com.faultlens.api.account.AccountRecovery;
import com.faultlens.api.account.AuthRateLimiter;
import com.faultlens.api.account.AuthTokenService;
import com.faultlens.api.account.AuthTokenService.TokenType;
import com.faultlens.api.account.EmailChangeService;
import com.faultlens.api.account.EmailPolicy;
import com.faultlens.api.account.IdentifierResolver;
import com.faultlens.api.account.LocalePolicy;
import com.faultlens.api.account.PasswordPolicy;
import com.faultlens.api.account.PendingAccountPolicy;
import com.faultlens.api.account.UserAccountConflicts;
import com.faultlens.api.account.UsernamePolicy;
import com.faultlens.api.account.UsernameReservationStore;
import com.faultlens.api.dto.AuthDtos.ChangePasswordRequest;
import com.faultlens.api.dto.AuthDtos.LoginRequest;
import com.faultlens.api.dto.AuthDtos.ProfileResponse;
import com.faultlens.api.dto.AuthDtos.ProfileUpdateResponse;
import com.faultlens.api.dto.AuthDtos.TokenResponse;
import com.faultlens.api.dto.AuthDtos.UpdateProfileRequest;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.security.JwtService;
import com.faultlens.api.security.LoginAttemptLimiter;
import com.faultlens.api.security.LoginLockedException;
import com.faultlens.api.security.RefreshTokenStore;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.FaultLensException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Login, token refresh and the caller's own account.
 *
 * <p>Sessions (P07): a short-lived access JWT ({@code faultlens.jwt.expiration-ms}, 15 minutes)
 * plus a single-use refresh token that the controller puts into an HttpOnly cookie. Refreshing
 * re-reads the user, so role changes and deletions take effect within one access-token lifetime.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AuthService {
    /**
     * Valid BCrypt cost-10 hash used when an identifier matches no account or a passwordless
     * (external-provider-only) account, so password verification work runs regardless and timing
     * does not distinguish unknown accounts from wrong passwords. Never accepted as a match.
     */
    static final String DUMMY_PASSWORD_HASH = PasswordPolicy.DUMMY_BCRYPT_HASH;

    private final UserAccountRepository userRepository;
    private final IdentifierResolver identifierResolver;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final RefreshTokenStore refreshTokens;
    private final LoginAttemptLimiter loginLimiter;
    private final PendingAccountPolicy pendingAccounts;
    private final AuthTokenService tokenService;
    private final AuthRateLimiter rateLimiter;
    private final AccountRecovery accountRecovery;
    private final EmailChangeService emailChangeService;
    private final UsernameReservationStore usernameReservations;
    private final AccountPasswordLock passwordLock;
    private final TransactionTemplate transaction;

    /** Response body plus the refresh token for the cookie ({@code null}: none issued). */
    public record AuthSession(TokenResponse token, String refreshToken) {
    }

    /**
     * Authenticates a user by username or e-mail. After too many failures the resolved account
     * (or unknown identifier) is locked for a while, whether or not the next password is right.
     *
     * <p>Runs outside the class-level read-only transaction ({@link Propagation#NOT_SUPPORTED}) so
     * BCrypt never holds a database connection or row lock. Once BCrypt succeeds, a short read-write
     * transaction locks the user row ({@code FOR NO KEY UPDATE}), reads the stored hash freshly from
     * PostgreSQL (bypassing the persistence context), verifies the hash is unchanged and the account
     * is still live and activated, and issues the refresh token before the lock is released. That
     * prevents an in-flight login from obtaining a new-epoch session after a concurrent password reset
     * or change.
     *
     * <p>Anti-enumeration: sign-in always runs BCrypt (against {@link #DUMMY_PASSWORD_HASH} when no
     * account or no password exists) and answers {@code 401 AUTH_FAILED} for every failure,
     * including a never-activated (pending) self-registered account whose password IS correct. A
     * distinct "e-mail not verified" answer would let someone who registers {@code (u, e, p)} and
     * then signs in as {@code (u, p)} learn whether {@code e} was already an activated account
     * (401) or new (403). The UI shows a neutral hint about verifying the e-mail instead. A
     * pending account past its 48h life is treated as non-existent.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AuthSession login(LoginRequest request) {
        String identifier = request.username();
        UserAccount user = identifierResolver.resolve(identifier).orElse(null);
        if (user != null && (user.isDeleted() || pendingAccounts.isExpiredPending(user))) {
            user = null;
        }
        // A never-activated (pending) account is keyed by the typed identifier like an unknown one:
        // keyed by id, its username and e-mail would share a counter while an activated account's
        // does not, which would tell a new e-mail from a registered one (lock u, then try the e-mail).
        boolean pending = user != null && user.getActivatedAt() == null;
        Long accountId = user == null || pending ? null : user.getId();
        if (loginLimiter.isLocked(accountId, identifier)) {
            throw new LoginLockedException(loginLimiter.lockDuration());
        }
        String storedHash = user == null ? null : user.getPassword();
        boolean hasPassword = storedHash != null && !storedHash.isBlank();
        boolean overByteLimit = PasswordPolicy.utf8ByteLength(request.password()) > PasswordPolicy.MAX_BYTES;
        boolean passwordMatches = !overByteLimit && passwordEncoder.matches(
                request.password(), hasPassword ? storedHash : DUMMY_PASSWORD_HASH);
        if (overByteLimit) {
            // Still pay BCrypt work so >72-byte passwords never throw 500 or leak timing.
            passwordEncoder.matches("dummy-password-for-timing", DUMMY_PASSWORD_HASH);
        }
        if (!hasPassword || !passwordMatches || pending) {
            loginLimiter.recordFailure(accountId, identifier);
            throw new BadCredentialsException("Invalid username or password");
        }
        long userId = user.getId();
        AuthSession session = transaction.execute(status -> {
            AccountPasswordLock.CheckResult checked = passwordLock.lockAndVerifyHash(userId, storedHash);
            if (!checked.matched() || checked.user().getActivatedAt() == null) {
                return null;
            }
            return sessionFor(checked.user());
        });
        if (session == null) {
            // Password changed or account was deleted/deactivated while BCrypt ran: answer generically
            // without recording a failed attempt.
            throw new BadCredentialsException("Invalid username or password");
        }
        loginLimiter.reset(accountId, identifier);
        return session;
    }

    /**
     * Issues an access JWT and refresh token for an already-authenticated/verified account. Callers
     * should invoke this while still holding the account's row lock so any concurrent recovery
     * invalidates the issued epoch.
     */
    @Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
    public AuthSession issueSession(UserAccount user) {
        return sessionFor(user);
    }

    /**
     * Exchanges a refresh token for a new access token and a new refresh token (rotation).
     */
    public AuthSession refresh(String refreshToken) {
        RefreshTokenStore.ConsumedSession consumed = refreshTokens.consumeSession(refreshToken)
                .orElseThrow(() -> new BadCredentialsException("Session expired; please log in again"));
        UserAccount user = userRepository.findById(consumed.userId())
                .filter(account -> !account.isDeleted())
                .orElseThrow(() -> new BadCredentialsException("Session expired; please log in again"));
        // The rotated token keeps the consumed token's epoch: a revocation that happened since then
        // makes it stale instead of being overwritten by a fresh-epoch token.
        String refresh = refreshTokens.issue(user.getId(), consumed.epoch()).orElse(null);
        return new AuthSession(accessTokenFor(user), refresh);
    }

    /** Ends the session of this refresh token (idempotent). */
    public void logout(String refreshToken) {
        refreshTokens.revoke(refreshToken);
    }

    /**
     * Bumps the user's session epoch and revokes every refresh token fail-closed (503 if Redis is
     * unavailable), and drops a pending e-mail change and any foreign linked identities: signing out
     * everywhere is how an account is taken back, so an address change or foreign Google link an
     * intruder started must not survive it. Access tokens already issued stay valid for at most
     * their lifetime (15 minutes, ADR 0005).
     */
    @Transactional
    public void revokeAllSessions(long userId) {
        lockLiveUser(userId);
        accountRecovery.onRecovery(userId);
        refreshTokens.revokeAllStrict(userId);
    }

    /**
     * Returns the profile of the authenticated user.
     */
    public ProfileResponse getProfile(long userId) {
        UserAccount user = findUserById(userId);
        return new ProfileResponse(
                user.getUsername(),
                user.getEmail(),
                user.getRole(),
                user.getEmailVerifiedAt() != null,
                user.getLocale(),
                user.hasPassword(),
                user.getPendingEmail());
    }

    /**
     * Updates the profile (username, locale, optional e-mail change request) of the authenticated
     * user.
     *
     * <p>Changing {@code locale} requires no password. Changing the e-mail address requires a local
     * password (passwordless accounts receive {@code 409 PASSWORD_REQUIRED}) and verifies the
     * current password (counting wrong attempts toward login lockout); instead of swapping the
     * address immediately, it stores {@code pending_email}, keeps {@code email} and
     * {@code email_verified_at} untouched, issues a 24-hour {@code EMAIL_CHANGE} token bound to the
     * new address (burning any earlier open {@code EMAIL_CHANGE} token), queues a confirmation link
     * to the new address, and notifies the current address with a single-use cancel link
     * ({@code EMAIL_CHANGE_CANCEL}, bound the same way).
     *
     * <p>A change request mails two addresses, so it is rate limited like the other account mails:
     * per account, per client IP (the e-mail confirmation bucket) and per new address (429 with
     * {@code Retry-After}). An address held only by a never-activated registration does not count as
     * taken (the confirmation replaces it, see {@code EmailChangeService}).
     */
    @Transactional
    public ProfileUpdateResponse updateProfile(long userId, UpdateProfileRequest request, String clientIp) {
        // Row lock: a stale snapshot must not be able to write an older e-mail back over a newer one.
        UserAccount user = lockLiveUser(userId);
        // Omitting username (null) leaves it unchanged, like email. Existing legacy usernames may not
        // match A5; keep them untouched when unchanged, but enforce A5 + lower-case normalization on any rename.
        String newUsername = user.getUsername();
        if (request.username() != null) {
            String rawUsername = request.username().trim();
            newUsername = rawUsername.equals(user.getUsername())
                    ? user.getUsername()
                    : UsernamePolicy.normalizeAndValidate(rawUsername);
        }

        if (request.locale() != null) {
            user.setLocale(LocalePolicy.normalize(request.locale()));
        }

        String oldEmail = user.getEmail();
        String newPendingEmail = null;
        boolean emailChangeRequested = false;

        if (request.email() != null) {
            String canonicalOld = EmailPolicy.canonical(oldEmail);
            String canonicalReq = EmailPolicy.canonical(request.email());
            if (Objects.equals(canonicalReq, canonicalOld)) {
                // Case-only edit (or unchanged): normalize ASCII address without requiring password
                // or re-verification.
                if (canonicalOld != null && EmailPolicy.isAscii(request.email())) {
                    user.setEmail(EmailPolicy.normalize(request.email()));
                }
            } else {
                String normalizedNew = EmailPolicy.normalize(request.email());
                if (normalizedNew == null) {
                    throw new FaultLensException("E-mail address is required", EmailPolicy.INVALID_EMAIL);
                }
                if (!user.hasPassword()) {
                    throw new ConflictException(
                            "Set a password before changing your e-mail address", "PASSWORD_REQUIRED");
                }
                String currentPassword = request.currentPassword();
                if (currentPassword == null || currentPassword.isBlank()) {
                    if (loginLimiter.isLocked(user.getId(), user.getUsername())) {
                        throw new LoginLockedException(loginLimiter.lockDuration());
                    }
                    throw new FaultLensException(
                            "Current password is required to change your e-mail address",
                            "CURRENT_PASSWORD_REQUIRED");
                }
                if (!verifyCurrentPassword(user, currentPassword)) {
                    throw new FaultLensException("Current password is incorrect", "INVALID_CURRENT_PASSWORD");
                }
                // Run per-user, per-IP and per-address limiters BEFORE the lookup so registered and
                // unregistered addresses spend the same budget and neither can be probed freely.
                rateLimiter.checkEmailChangeForUser(userId);
                rateLimiter.checkEmailConfirmIp(clientIp);
                rateLimiter.checkMailForEmail(normalizedNew);
                if (isOtherActivatedUser(userRepository.findByEmailIgnoreCase(normalizedNew), userId)
                        || isOtherActivatedUser(userRepository.findByUsernameIgnoreCase(normalizedNew), userId)) {
                    throw new ConflictException("Email is already in use", "EMAIL_TAKEN");
                }
                newPendingEmail = normalizedNew;
                emailChangeRequested = true;
            }
        }

        if (!newUsername.equalsIgnoreCase(user.getUsername())
                && (isOtherUser(userRepository.findByUsernameIgnoreCase(newUsername), userId)
                        || isOtherUser(userRepository.findByEmailIgnoreCase(newUsername), userId)
                        || usernameReservations.isReservedByOther(newUsername, null))) {
            throw new ConflictException("Username is already taken", "USERNAME_TAKEN");
        }

        user.setUsername(newUsername);
        if (emailChangeRequested) {
            user.setPendingEmail(newPendingEmail);
            user.setPendingEmailRequestedAt(Instant.now());
        }
        UserAccount saved;
        try {
            saved = userRepository.saveAndFlush(user);
        } catch (DataIntegrityViolationException ex) {
            ConflictException conflict = UserAccountConflicts.toConflict(ex).orElse(null);
            if (conflict != null) {
                throw conflict;
            }
            throw ex;
        }
        if (emailChangeRequested) {
            emailChangeService.issueAndSendConfirmation(
                    userId, saved.getUsername(), newPendingEmail, oldEmail, saved.getLocale());
        }
        TokenResponse token = accessTokenFor(saved);
        return new ProfileUpdateResponse(
                saved.getUsername(),
                saved.getEmail(),
                saved.getRole(),
                saved.getEmailVerifiedAt() != null,
                saved.getLocale(),
                saved.hasPassword(),
                saved.getPendingEmail(),
                token.token(),
                token.expiresAt());
    }

    /**
     * Changes the password of the authenticated user, clears the password-change requirement,
     * burns open {@code PASSWORD_RESET} tokens, and ends every other session fail-closed (a fresh
     * refresh token is issued for this one).
     *
     * <p>A wrong current password is reported as 400 (not 401): the caller is authenticated, and a
     * 401 would make the frontend log the user out. If Redis cannot revoke existing refresh
     * tokens, this fails closed with 503 and rolls back the password change.
     *
     * <p>The row stays locked from the read to the commit, so this full-row write cannot bring back
     * an account deleted meanwhile (a deleted account gets 401). A pending e-mail change and open
     * account deletion links are dropped: a new password is how an account is taken back.
     */
    @Transactional
    public AuthSession changePassword(long userId, ChangePasswordRequest request) {
        UserAccount user = lockLiveUser(userId);
        // Same lockout counter as sign-in and the e-mail change: a stolen access token must not
        // allow unlimited guesses of the current password here.
        if (!verifyCurrentPassword(user, request.currentPassword())) {
            throw new FaultLensException("Current password is incorrect", "INVALID_CURRENT_PASSWORD");
        }
        if (request.newPassword().equals(request.currentPassword())) {
            throw new FaultLensException("New password must differ from the current password", "PASSWORD_REUSED");
        }
        PasswordPolicy.validate(request.newPassword());
        // The first forced password change of a new staff account (never had a confirmed address)
        // is not a recovery: preserve its initial pending_email. A pre-reset access token can still
        // reach PUT /auth/profile for up to 15 minutes (JwtAuthFilter checks the token claim), but
        // updateProfile verifies the current password under the user's row lock so an intruder who
        // does not know the new password cannot plant a pending_email. Real recoveries always drop it.
        boolean keepInitialPendingEmail = user.isMustChangePassword()
                && (user.getEmail() == null || user.getEmail().isBlank())
                && user.getEmailVerifiedAt() == null;
        user.setPassword(passwordEncoder.encode(request.newPassword()));
        user.setMustChangePassword(false);
        // Flushed before the JDBC writes below, so the entity cannot write its stale pending address back.
        UserAccount saved = userRepository.saveAndFlush(user);
        if (saved.getId() != null) {
            tokenService.burnOpenTokens(saved.getId(), TokenType.PASSWORD_RESET, TokenType.ACCOUNT_DELETE);
            accountRecovery.onRecovery(saved.getId(), keepInitialPendingEmail);
            refreshTokens.revokeAllStrict(saved.getId());
        }
        return sessionFor(saved);
    }

    /**
     * Verifies {@code candidatePassword} against {@code user}'s stored password hash using the
     * shared per-account login lockout counter and constant-work BCrypt fallback.
     *
     * <p>Runs outside any DB transaction ({@link Propagation#NOT_SUPPORTED}) so BCrypt CPU work
     * does not hold a database connection when invoked via the Spring proxy (e.g. from
     * {@code AccountIdentityService}).
     *
     * @throws LoginLockedException when the account is currently locked
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public boolean verifyCurrentPassword(UserAccount user, String candidatePassword) {
        if (loginLimiter.isLocked(user.getId(), user.getUsername())) {
            throw new LoginLockedException(loginLimiter.lockDuration());
        }
        String storedHash = user.getPassword();
        boolean hasPassword = storedHash != null && !storedHash.isBlank();
        boolean overByteLimit = candidatePassword != null
                && PasswordPolicy.utf8ByteLength(candidatePassword) > PasswordPolicy.MAX_BYTES;
        boolean matches = candidatePassword != null && !overByteLimit && hasPassword
                && passwordEncoder.matches(candidatePassword, storedHash);
        if (candidatePassword == null || overByteLimit || !hasPassword) {
            passwordEncoder.matches("dummy-password-for-timing", DUMMY_PASSWORD_HASH);
        }
        if (!matches) {
            loginLimiter.recordFailure(user.getId(), user.getUsername());
            return false;
        }
        loginLimiter.reset(user.getId(), user.getUsername());
        return true;
    }

    private static boolean isOtherUser(Optional<UserAccount> match, long userId) {
        return match.isPresent() && !Long.valueOf(userId).equals(match.get().getId());
    }

    /** A never-activated registration does not hold its address against an e-mail change. */
    private static boolean isOtherActivatedUser(Optional<UserAccount> match, long userId) {
        return isOtherUser(match, userId) && match.get().getActivatedAt() != null;
    }

    /** The caller's live account under a row lock until the transaction ends; 401 when deleted. */
    private UserAccount lockLiveUser(long userId) {
        return userRepository.findByIdForUpdate(userId)
                .filter(account -> !account.isDeleted())
                .orElseThrow(() -> new BadCredentialsException("User not found"));
    }

    private UserAccount findUserById(long userId) {
        return userRepository.findById(userId)
                .filter(account -> !account.isDeleted())
                .orElseThrow(() -> new BadCredentialsException("User not found"));
    }

    private AuthSession sessionFor(UserAccount user) {
        String refresh = user.getId() == null ? null : refreshTokens.issue(user.getId()).orElse(null);
        return new AuthSession(accessTokenFor(user), refresh);
    }

    private TokenResponse accessTokenFor(UserAccount user) {
        String token = jwtService.generateToken(
                user.getId(), user.getUsername(), List.of(user.getRole()), user.isMustChangePassword());
        return new TokenResponse(token, jwtService.expiresAt(), user.isMustChangePassword());
    }
}
