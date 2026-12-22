package com.faultlens.api.account;

import com.faultlens.api.account.AuthTokenService.ConsumeResult;
import com.faultlens.api.account.AuthTokenService.ConsumeStatus;
import com.faultlens.api.account.AuthTokenService.TokenType;
import com.faultlens.api.dto.AuthDtos.AuthConfigResponse;
import com.faultlens.api.dto.AuthDtos.RegisterRequest;
import com.faultlens.api.dto.AuthDtos.RegistrationAcceptedResponse;
import com.faultlens.api.dto.AuthDtos.ResendVerificationRequest;
import com.faultlens.api.dto.AuthDtos.VerifyEmailRequest;
import com.faultlens.api.mail.AccountMailer;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.security.Roles;
import com.faultlens.api.service.AuthService;
import com.faultlens.api.service.AuthService.AuthSession;
import com.faultlens.api.workspace.WorkspaceProvisioner;
import com.faultlens.api.workspace.WorkspaceType;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.FaultLensException;
import com.faultlens.common.exception.ForbiddenException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Self-service registration, e-mail verification, and verification resend (P11 / 13).
 *
 * <p>Security &amp; anti-enumeration rules:
 * <ul>
 *   <li>{@link #register} decides {@code 409 USERNAME_TAKEN} BEFORE branching on the e-mail (DB
 *       holders other than the pending account being replaced, plus 48h Redis reservations held by
 *       another e-mail). Whether the e-mail is new, replaces a never-activated pending account, or
 *       already belongs to an activated account, the HTTP response is always {@code 202}.</li>
 *   <li>Pre-hijack defence (two layers): re-registering an e-mail that belongs to a never-activated
 *       account deletes that pending row (cascading tokens, pending metadata, identities) and
 *       creates a fresh account from the new request; additionally, {@link #verifyEmail} requires
 *       the password chosen at registration. A wrong password returns a generic {@code 400
 *       VERIFICATION_FAILED} without consuming the token; five wrong passwords burn that token.
 *       This counter is keyed by the token (never by the account), so it cannot be tripped through
 *       {@code /login} to lock the real owner out.</li>
 *   <li>A pending account lives exactly {@code created_at + 48h} ({@link PendingAccountPolicy}):
 *       past that instant it is treated as non-existent and deleted on touch. Existing activated
 *       addresses keep the "already registered" mail path and reserve the requested username in
 *       Redis until the same instant (registration time + 48h), so the name frees up at the same
 *       moment on both paths.</li>
 *   <li>{@link #resendVerification} never extends the account; the new token's expiry is capped at
 *       {@code min(issue + 24h, created_at + 48h)}.</li>
 *   <li>{@code REGISTRATION_ENABLED=false} rejects register, verify-email, and resend-verification
 *       with {@code 403 REGISTRATION_DISABLED}.</li>
 *   <li>Outbound e-mails run strictly after the database transaction commits; mail failures log
 *       only a masked address and exception type (never the raw address, token, or raw message).
 *       TODO(task 14): the real mailer must be asynchronous / off the request path, otherwise the
 *       response time reveals whether a mail was actually sent (pending vs. existing account).</li>
 * </ul>
 */
@Slf4j
@Service
public class RegistrationService {
    private static final int DEFAULT_WORKSPACE_RESTORE_DAYS = 30;

    private final AuthProperties properties;
    private final UserAccountRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthTokenService tokenService;
    private final AuthRateLimiter rateLimiter;
    private final UsernameReservationStore usernameReservations;
    private final PendingAccountPolicy pendingAccounts;
    private final PendingAccountCleaner pendingAccountCleaner;
    private final AccountMailer mailer;
    private final WorkspaceProvisioner workspaceProvisioner;
    private final AuthService authService;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final int workspaceRestoreDays;

    @Autowired
    public RegistrationService(
            AuthProperties properties,
            UserAccountRepository userRepository,
            PasswordEncoder passwordEncoder,
            AuthTokenService tokenService,
            AuthRateLimiter rateLimiter,
            UsernameReservationStore usernameReservations,
            PendingAccountPolicy pendingAccounts,
            PendingAccountCleaner pendingAccountCleaner,
            AccountMailer mailer,
            WorkspaceProvisioner workspaceProvisioner,
            AuthService authService,
            JdbcTemplate jdbc,
            TransactionTemplate transaction,
            @Value("${faultlens.workspaces.purge-after-days:" + DEFAULT_WORKSPACE_RESTORE_DAYS + "}")
            int workspaceRestoreDays) {
        this.properties = properties;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.rateLimiter = rateLimiter;
        this.usernameReservations = usernameReservations;
        this.pendingAccounts = pendingAccounts;
        this.pendingAccountCleaner = pendingAccountCleaner;
        this.mailer = mailer;
        this.workspaceProvisioner = workspaceProvisioner;
        this.authService = authService;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.workspaceRestoreDays = Math.max(0, workspaceRestoreDays);
    }

    RegistrationService(
            AuthProperties properties,
            UserAccountRepository userRepository,
            PasswordEncoder passwordEncoder,
            AuthTokenService tokenService,
            AuthRateLimiter rateLimiter,
            UsernameReservationStore usernameReservations,
            PendingAccountPolicy pendingAccounts,
            PendingAccountCleaner pendingAccountCleaner,
            AccountMailer mailer,
            WorkspaceProvisioner workspaceProvisioner,
            AuthService authService,
            JdbcTemplate jdbc,
            TransactionTemplate transaction) {
        this(properties, userRepository, passwordEncoder, tokenService, rateLimiter, usernameReservations,
                pendingAccounts, pendingAccountCleaner, mailer, workspaceProvisioner, authService, jdbc,
                transaction, DEFAULT_WORKSPACE_RESTORE_DAYS);
    }

    public AuthConfigResponse config() {
        boolean mailConfigured = mailer.isConfigured();
        return new AuthConfigResponse(
                properties.isRegistrationEnabled() && mailConfigured,
                properties.isGoogleEnabled(),
                properties.isPasswordResetEnabled() && mailConfigured,
                workspaceRestoreDays);
    }

    public RegistrationAcceptedResponse register(RegisterRequest request, String clientIp) {
        requireRegistrationEnabled();
        rateLimiter.checkRegisterIp(clientIp);

        String username = UsernamePolicy.normalizeAndValidate(request.username());
        PasswordPolicy.validate(request.password());
        String email = normalizeEmail(request.email());
        WorkspaceType accountType = request.accountType();
        String workspaceName = normalizeWorkspaceName(accountType, request.workspaceName(), username);
        String locale = LocalePolicy.normalizeOptional(request.locale());

        // Spent first (hourly + daily), before any username/e-mail branching, so the limiter never
        // depends on what the database says.
        rateLimiter.checkMailForEmail(email);

        // Hash before entering the transaction so BCrypt CPU time never holds a DB connection.
        String passwordHash = passwordEncoder.encode(request.password());
        pendingAccountCleaner.purgeExpiredPending();

        RegistrationOutcome outcome;
        try {
            outcome = transaction.execute(status -> {
                Instant now = Instant.now();
                // Serialize registrations that compete for the same username (and the same e-mail):
                // the username decision, the account insert and the Redis reservation below are one
                // atomic step per name, so two concurrent requests behave exactly like two
                // sequential ones on every path (new, pending, activated). Fixed lock order
                // (username, then e-mail) keeps it deadlock free.
                AccountNameLocks.lock(jdbc, username, email);

                List<ExistingAccount> existingMatches = findAndLockByEmailOrLegacyUsername(email);
                Optional<ExistingAccount> active = existingMatches.stream()
                        .filter(a -> a.activated() || a.hasMembership())
                        .findFirst();
                ExistingAccount pending = active.isPresent() ? null : existingMatches.stream()
                        .findFirst().orElse(null);

                // Username check precedes the e-mail branch (no existence oracle). The pending
                // account being replaced may hold the very name being requested (the same person
                // registering again), and a reservation made by this same e-mail is their own.
                Long replacedId = pending == null ? null : pending.id();
                if (isUsernameHeldByOther(username, replacedId)
                        || usernameReservations.isReservedByOther(username, email)) {
                    throw new ConflictException("Username is already taken", "USERNAME_TAKEN");
                }

                if (active.isPresent()) {
                    ExistingAccount existing = active.get();
                    // Reserve INSIDE the lock, before commit: a competing request for this name sees
                    // the reservation exactly as it would see the pending account created on the
                    // new-e-mail path.
                    usernameReservations.reserve(
                            username, email, Duration.between(Instant.now(), now.plus(properties.getUnverifiedAccountTtl())));
                    return RegistrationOutcome.alreadyRegistered(
                            email, existing.username(), existing.locale(), null, null);
                }

                String replacedUsername = null;
                Instant replacedUntil = null;
                if (pending != null) {
                    // Never-activated pending account: delete it (tokens, pending_registrations,
                    // user_identities cascade) and replace it cleanly with the new registration.
                    if (!pendingAccountCleaner.deletePendingRow(pending.id())) {
                        usernameReservations.reserve(
                                username, email, Duration.between(Instant.now(), now.plus(properties.getUnverifiedAccountTtl())));
                        return RegistrationOutcome.alreadyRegistered(
                                email, pending.username(), pending.locale(), null, null);
                    }
                    Instant until = pendingAccounts.expiresAt(pending.createdAt());
                    if (until.isAfter(now) && !pending.username().equalsIgnoreCase(username)) {
                        replacedUsername = pending.username();
                        replacedUntil = until;
                    }
                }

                UserAccount user = UserAccount.builder()
                        .username(username)
                        .email(email)
                        .password(passwordHash)
                        .role(Roles.VIEWER)
                        .platformAdmin(false)
                        .mustChangePassword(false)
                        .createdAt(now)
                        .activatedAt(null)
                        .emailVerifiedAt(null)
                        .locale(locale)
                        .managedByWorkspaceId(null)
                        .build();
                UserAccount saved = userRepository.saveAndFlush(user);

                Timestamp nowTs = Timestamp.from(now);
                jdbc.update(
                        "INSERT INTO pending_registrations "
                                + "(user_id, account_type, workspace_name, created_at) VALUES (?, ?, ?, ?)",
                        saved.getId(), accountType.name(), workspaceName, nowTs);

                String rawToken = tokenService.issue(
                        saved.getId(), TokenType.EMAIL_VERIFY, pendingAccounts.expiresAt(now));
                if (replacedUsername != null) {
                    // The replaced pending account's name stays taken until its own end (still under the lock
                    // of the NEW username; the old name is only a best-effort reservation).
                    usernameReservations.reserve(replacedUsername, email, Duration.between(now, replacedUntil));
                }
                return RegistrationOutcome.created(email, saved.getUsername(), rawToken, locale, null, null);
            });
        } catch (DataIntegrityViolationException ex) {
            ConflictException conflict = UserAccountConflicts.toConflict(ex).orElse(null);
            if (conflict != null) {
                if ("USERNAME_TAKEN".equals(conflict.getErrorCode())) {
                    throw conflict;
                }
                if ("EMAIL_TAKEN".equals(conflict.getErrorCode())) {
                    // Concurrent registration raced on the same e-mail: preserve anti-enumeration.
                    Optional<UserAccount> existing = userRepository.findByEmailIgnoreCase(email);
                    String existingUser = existing.map(UserAccount::getUsername).orElse(username);
                    String existingLocale = existing.map(UserAccount::getLocale).orElse(locale);
                    outcome = RegistrationOutcome.alreadyRegistered(
                            email, existingUser, existingLocale, username,
                            Instant.now().plus(properties.getUnverifiedAccountTtl()));
                } else {
                    throw ex;
                }
            } else {
                throw ex;
            }
        }

        if (outcome != null && outcome.reserveUsername() != null) {
            usernameReservations.reserve(
                    outcome.reserveUsername(), email, Duration.between(Instant.now(), outcome.reserveUntil()));
        }
        sendMailSafely(outcome);
        return RegistrationAcceptedResponse.ACCEPTED;
    }

    /**
     * Verifies the password chosen at registration, atomically consumes the one-time verification
     * token, activates the account with a row lock + conditional update (preventing double
     * provisioning), creates the workspace ({@code OWNER}) and initial {@code Genel} project in
     * one transaction, and returns a fresh session (access JWT + refresh token).
     */
    public AuthSession verifyEmail(VerifyEmailRequest request, String clientIp) {
        requireRegistrationEnabled();
        rateLimiter.checkVerifyIp(clientIp);

        // Phase 1 (outside DB write lock): inspect token and verify password via BCrypt so
        // wrong passwords neither hold DB locks nor consume the single-use verification token.
        ConsumeResult peek = tokenService.inspect(request.token(), TokenType.EMAIL_VERIFY);
        if (peek.status() == ConsumeStatus.EXPIRED) {
            throw new FaultLensException("Verification link has expired", "TOKEN_EXPIRED");
        }
        if (peek.status() == ConsumeStatus.ALREADY_USED) {
            if (peek.userId() != null) {
                Optional<UserAccount> existing = userRepository.findById(peek.userId());
                if (existing.isPresent() && existing.get().getEmailVerifiedAt() != null) {
                    throw new FaultLensException("Email address is already verified", "ALREADY_VERIFIED");
                }
            }
            throw new FaultLensException("Verification link is invalid or has already been used", "INVALID_TOKEN");
        }
        if (peek.status() != ConsumeStatus.VALID || peek.userId() == null) {
            throw new FaultLensException("Verification link is invalid or has already been used", "INVALID_TOKEN");
        }

        long targetUserId = peek.userId();
        UserAccount candidate = userRepository.findById(targetUserId)
                .orElseThrow(() -> new FaultLensException("Verification link is invalid", "INVALID_TOKEN"));
        if (candidate.getEmailVerifiedAt() != null || candidate.getActivatedAt() != null) {
            throw new FaultLensException("Email address is already verified", "ALREADY_VERIFIED");
        }

        if (pendingAccounts.isExpiredPending(candidate)) {
            // Past its 48h life the pending account no longer exists: remove it and answer generically.
            transaction.executeWithoutResult(status ->
                    pendingAccountCleaner.deletePendingAndReleaseUsername(targetUserId, candidate.getUsername()));
            throw new FaultLensException("Verification link is invalid or has already been used", "INVALID_TOKEN");
        }

        // Reserve the attempt BEFORE the BCrypt check (atomic conditional UPDATE): parallel guesses
        // cannot all run, and after N attempts the token no longer works. Own counter keyed by the
        // token, NOT the sign-in limiter (which anybody can trip through /login).
        int maxAttempts = properties.getVerifyMaxAttemptsPerToken();
        OptionalInt attempt = tokenService.reserveAttempt(request.token(), TokenType.EMAIL_VERIFY, maxAttempts);
        if (attempt.isEmpty()) {
            throw new FaultLensException("Verification link is invalid or has already been used", "INVALID_TOKEN");
        }

        String storedHash = candidate.getPassword();
        boolean hasPassword = storedHash != null && !storedHash.isBlank();
        boolean overByteLimit = PasswordPolicy.utf8ByteLength(request.password()) > PasswordPolicy.MAX_BYTES;
        boolean passwordMatches = !overByteLimit && hasPassword
                && passwordEncoder.matches(request.password(), storedHash);
        if (overByteLimit || !hasPassword) {
            passwordEncoder.matches("dummy-password-for-timing", PasswordPolicy.DUMMY_BCRYPT_HASH);
        }
        if (!passwordMatches) {
            if (attempt.getAsInt() >= maxAttempts) {
                tokenService.burn(request.token(), TokenType.EMAIL_VERIFY);
                throw new FaultLensException(
                        "Verification link is invalid or has already been used", "INVALID_TOKEN");
            }
            throw new FaultLensException("Verification failed", "VERIFICATION_FAILED");
        }

        // Phase 2 (serialized on the user row): consume token, conditionally activate, provision.
        UserAccount verifiedUser = transaction.execute(status -> {
            List<LockedUser> locked = jdbc.query(
                    "SELECT id, username, email, role, must_change_password, activated_at, email_verified_at "
                            + "FROM users WHERE id = ? FOR UPDATE",
                    (rs, row) -> new LockedUser(
                            rs.getLong("id"),
                            rs.getString("username"),
                            rs.getString("email"),
                            rs.getString("role"),
                            rs.getBoolean("must_change_password"),
                            rs.getTimestamp("activated_at") != null,
                            rs.getTimestamp("email_verified_at") != null),
                    targetUserId);
            if (locked.isEmpty()) {
                throw new FaultLensException("Verification link is invalid", "INVALID_TOKEN");
            }
            LockedUser user = locked.getFirst();
            if (user.emailVerified() || user.activated()) {
                throw new FaultLensException("Email address is already verified", "ALREADY_VERIFIED");
            }

            ConsumeResult consumed = tokenService.consumeDetailed(request.token(), TokenType.EMAIL_VERIFY);
            if (consumed.status() == ConsumeStatus.EXPIRED) {
                throw new FaultLensException("Verification link has expired", "TOKEN_EXPIRED");
            }
            if (consumed.status() == ConsumeStatus.ALREADY_USED) {
                throw new FaultLensException("Verification link is invalid or has already been used", "INVALID_TOKEN");
            }
            if (!consumed.isConsumed() || !Long.valueOf(targetUserId).equals(consumed.userId())) {
                throw new FaultLensException("Verification link is invalid or has already been used", "INVALID_TOKEN");
            }

            Instant now = Instant.now();
            Timestamp nowTs = Timestamp.from(now);
            int activatedRows = jdbc.update(
                    "UPDATE users SET email_verified_at = ?, activated_at = ? "
                            + "WHERE id = ? AND activated_at IS NULL",
                    nowTs, nowTs, targetUserId);
            if (activatedRows != 1) {
                throw new FaultLensException("Email address is already verified", "ALREADY_VERIFIED");
            }

            PendingRegistration pending = findPendingRegistration(targetUserId)
                    .orElse(new PendingRegistration(WorkspaceType.PERSONAL, user.username()));

            workspaceProvisioner.provisionForNewAccount(
                    user.id(), user.username(), pending.accountType(), pending.workspaceName());

            jdbc.update("DELETE FROM pending_registrations WHERE user_id = ?", targetUserId);
            return UserAccount.builder()
                    .id(user.id())
                    .username(user.username())
                    .email(user.email())
                    .role(user.role())
                    .mustChangePassword(user.mustChangePassword())
                    .activatedAt(now)
                    .emailVerifiedAt(now)
                    .build();
        });

        return authService.issueSession(verifiedUser);
    }

    /**
     * Issues a fresh verification token for an unverified account and extends the pending
     * account's 48-hour cleanup window ({@code pending_registrations.last_sent_at}) from the resend
     * time so a newly issued 24-hour link can never outlive the pending account.
     */
    public RegistrationAcceptedResponse resendVerification(ResendVerificationRequest request, String clientIp) {
        requireRegistrationEnabled();
        rateLimiter.checkRegisterIp(clientIp);
        String email = normalizeEmail(request.email());
        rateLimiter.checkMailForEmail(email);

        pendingAccountCleaner.purgeExpiredPending();
        RegistrationOutcome outcome = transaction.execute(status -> {
            List<ResendTarget> targets = jdbc.query(
                    "SELECT id, username, email, locale, activated_at, created_at FROM users "
                            + "WHERE email IS NOT NULL AND lower(email) = lower(?) FOR UPDATE",
                    (rs, row) -> new ResendTarget(
                            rs.getLong("id"),
                            rs.getString("username"),
                            rs.getString("email"),
                            rs.getString("locale"),
                            rs.getTimestamp("activated_at") != null,
                            rs.getTimestamp("created_at").toInstant()),
                    email);
            if (targets.isEmpty() || targets.getFirst().activated()) {
                return RegistrationOutcome.none();
            }
            ResendTarget target = targets.getFirst();
            String rawToken = tokenService.issue(
                    target.id(), TokenType.EMAIL_VERIFY, pendingAccounts.expiresAt(target.createdAt()));
            return RegistrationOutcome.created(target.email(), target.username(), rawToken, target.locale(), null, null);
        });

        sendMailSafely(outcome);
        return RegistrationAcceptedResponse.ACCEPTED;
    }

    /** True when another account (not {@code exceptUserId}) already holds {@code username}. */
    private boolean isUsernameHeldByOther(String username, Long exceptUserId) {
        List<Long> holders = jdbc.query(
                "SELECT id FROM users WHERE lower(username) = lower(?) "
                        + "OR (email IS NOT NULL AND lower(email) = lower(?))",
                (rs, row) -> rs.getLong(1),
                username, username);
        return holders.stream().anyMatch(id -> !id.equals(exceptUserId));
    }

    private List<ExistingAccount> findAndLockByEmailOrLegacyUsername(String email) {
        return jdbc.query(
                """
                SELECT u.id, u.username, u.locale, u.activated_at, u.created_at,
                       EXISTS (SELECT 1 FROM workspace_members wm WHERE wm.user_id = u.id) AS has_membership
                  FROM users u
                 WHERE (u.email IS NOT NULL AND lower(u.email) = lower(?))
                    OR lower(u.username) = lower(?)
                 ORDER BY u.id
                   FOR UPDATE
                """,
                (rs, row) -> {
                    Timestamp createdAt = rs.getTimestamp("created_at");
                    Instant reference = createdAt != null ? createdAt.toInstant() : Instant.now();
                    return new ExistingAccount(
                            rs.getLong("id"),
                            rs.getString("username"),
                            rs.getString("locale"),
                            rs.getTimestamp("activated_at") != null,
                            reference,
                            rs.getBoolean("has_membership"));
                },
                email, email);
    }

    private void requireRegistrationEnabled() {
        if (!properties.isRegistrationEnabled() || !mailer.isConfigured()) {
            throw new ForbiddenException("Registration is currently disabled", "REGISTRATION_DISABLED");
        }
    }

    private Optional<PendingRegistration> findPendingRegistration(long userId) {
        List<PendingRegistration> rows = jdbc.query(
                "SELECT account_type, workspace_name FROM pending_registrations WHERE user_id = ?",
                (rs, row) -> new PendingRegistration(
                        WorkspaceType.valueOf(rs.getString("account_type")),
                        rs.getString("workspace_name")),
                userId);
        return rows.stream().findFirst();
    }

    private void sendMailSafely(RegistrationOutcome outcome) {
        if (outcome == null || outcome.kind() == MailKind.NONE) {
            return;
        }
        try {
            if (outcome.kind() == MailKind.VERIFICATION) {
                mailer.sendVerification(outcome.email(), outcome.username(), outcome.token(), outcome.locale());
            } else if (outcome.kind() == MailKind.ALREADY_REGISTERED) {
                mailer.sendAlreadyRegistered(outcome.email(), outcome.username(), outcome.locale());
            }
        } catch (RuntimeException ex) {
            // Never log the raw recipient address, token, or exception message (SMTP errors can
            // echo the recipient address); log only a masked address and exception class.
            log.error("Failed to dispatch account lifecycle e-mail (kind={}, recipient={}, error={})",
                    outcome.kind(), AccountMailer.maskEmail(outcome.email()), ex.getClass().getSimpleName());
        }
    }

    private static String normalizeEmail(String raw) {
        return EmailPolicy.normalizeRequired(raw);
    }

    private static String normalizeWorkspaceName(WorkspaceType accountType, String rawName, String username) {
        String trimmed = rawName == null ? "" : rawName.trim();
        if (accountType == WorkspaceType.COMPANY) {
            if (trimmed.length() < 2) {
                throw new FaultLensException(
                        "Workspace name must be at least 2 characters for company accounts",
                        "WORKSPACE_NAME_REQUIRED");
            }
            return trimmed;
        }
        if (trimmed.isEmpty()) {
            return username;
        }
        if (trimmed.length() < 2) {
            throw new FaultLensException("Workspace name must be at least 2 characters", "INVALID_WORKSPACE_NAME");
        }
        return trimmed;
    }

    private record PendingRegistration(WorkspaceType accountType, String workspaceName) {
    }

    private record ExistingAccount(
            long id, String username, String locale, boolean activated, Instant createdAt, boolean hasMembership) {
    }

    private record LockedUser(
            long id, String username, String email, String role, boolean mustChangePassword,
            boolean activated, boolean emailVerified) {
    }

    private record ResendTarget(
            long id, String username, String email, String locale, boolean activated, Instant createdAt) {
    }

    private enum MailKind {
        NONE,
        VERIFICATION,
        ALREADY_REGISTERED
    }

    private record RegistrationOutcome(
            MailKind kind,
            String email,
            String username,
            String token,
            String locale,
            String reserveUsername,
            Instant reserveUntil) {
        static RegistrationOutcome none() {
            return new RegistrationOutcome(MailKind.NONE, null, null, null, null, null, null);
        }

        static RegistrationOutcome created(
                String email, String username, String token, String locale,
                String reserveUsername, Instant reserveUntil) {
            return new RegistrationOutcome(
                    MailKind.VERIFICATION, email, username, token, locale, reserveUsername, reserveUntil);
        }

        static RegistrationOutcome alreadyRegistered(
                String email, String username, String locale, String reserveUsername, Instant reserveUntil) {
            return new RegistrationOutcome(
                    MailKind.ALREADY_REGISTERED, email, username, null, locale, reserveUsername, reserveUntil);
        }
    }
}
