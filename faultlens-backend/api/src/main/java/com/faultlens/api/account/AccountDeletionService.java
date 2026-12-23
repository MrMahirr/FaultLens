package com.faultlens.api.account;

import com.faultlens.api.account.AuthTokenService.ConsumeResult;
import com.faultlens.api.account.AuthTokenService.ConsumeStatus;
import com.faultlens.api.account.AuthTokenService.TokenType;
import com.faultlens.api.alarm.AlarmRulesChangedEvent;
import com.faultlens.api.dto.ErrorEnvelope.WorkspaceRef;
import com.faultlens.api.exception.UnauthorizedException;
import com.faultlens.api.mail.AccountMailer;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.security.LoginAttemptLimiter;
import com.faultlens.api.security.RefreshTokenStore;
import com.faultlens.api.security.Roles;
import com.faultlens.api.service.AccountNameScrubber;
import com.faultlens.api.service.AuthService;
import com.faultlens.api.workspace.DefaultWorkspaceMembership;
import com.faultlens.api.workspace.MembershipChangedEvent;
import com.faultlens.api.workspace.SoleOwnerException;
import com.faultlens.api.workspace.SuperOwners;
import com.faultlens.api.workspace.WorkspaceCatalog;
import com.faultlens.collector.service.CollectorOrchestrator;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.FaultLensException;
import com.faultlens.common.exception.ForbiddenException;
import com.faultlens.common.exception.ResourceNotFoundException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.function.IntFunction;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Account deletion and anonymization (P11 / 17), shared by self-service deletion, platform
 * administrator deletion ({@code DELETE /api/v1/platform/users/{id}}) and the removal of a staff
 * account from the workspace that manages it ({@link #deleteManagedAccount}, P11 / 18).
 *
 * <ul>
 *   <li>Self-deletion refuses company-managed accounts ({@code managed_by_workspace_id != null})
 *       with {@code 403 ACCOUNT_MANAGED}; platform administrator deletion may remove them.</li>
 *   <li>The last live platform administrator is refused with {@code 409 LAST_PLATFORM_ADMIN}
 *       (self-deletion) or {@code 400 LAST_ADMIN} (admin deletion): nobody could administer the
 *       installation any more.</li>
 *   <li>Sole owners of any live workspace with other members are refused with
 *       {@code 409 OWNERSHIP_TRANSFER_REQUIRED} (self-deletion, listing the blocking workspaces) or
 *       {@code 409 SOLE_OWNER} (admin deletion, listing their names). The owner hands the workspace
 *       over first ({@code POST /api/v1/workspaces/{id}/transfer-ownership}, P11 / 18); admin
 *       deletion transfers default-workspace ownership to the acting administrator.</li>
 *   <li>The default workspace is never soft-deleted: its sole member is refused with
 *       {@code 409 DEFAULT_WORKSPACE_OWNER} (the installation needs it; another member has to be
 *       added first). Other live workspaces where the user is the sole member are soft-deleted
 *       ({@code workspaces.deleted_at = now}) in the same transaction.</li>
 *   <li>Accounts with a local password verify it via {@link AuthService#verifyCurrentPassword}
 *       (outside any DB transaction, sharing login lockout) and delete immediately.</li>
 *   <li>Passwordless (Google-only) accounts receive a 30-minute single-use
 *       {@link TokenType#ACCOUNT_DELETE} link at their verified address; {@link #confirmDeletion}
 *       performs the deletion once confirmed.</li>
 *   <li>Deletion anonymizes {@code users} in place (keeping FKs from comments/events/assignments
 *       valid): the username becomes {@code deleted-<id>} (a reserved name), which also replaces the
 *       former username wherever a row stores it next to the account's id
 *       ({@link AccountNameScrubber}). Identities, tokens, memberships, notification settings and the
 *       invitations the account accepted are deleted, all sessions revoked fail-closed, the Redis
 *       username reservation released after
 *       commit, and a confirmation mailed to the former address after commit.</li>
 * </ul>
 *
 * <p>A super owner's account ({@link SuperOwners}) is deleted by nobody, itself included, until the right
 * is revoked with {@code deploy/super-owner.sh}: {@code 403 SUPER_OWNER_PROTECTED}, before anything is
 * written and without using up a deletion link.
 *
 * <p>Every deleting transaction takes its locks in the order of {@link DefaultWorkspaceMembership}:
 * the default workspace, then the account's row, then the account's other workspaces by id.
 */
@Slf4j
@Service
public class AccountDeletionService {
    /** One normal attempt and two with a random suffix; only a legacy account can hold the name. */
    static final int NAME_ATTEMPTS = 3;
    static final int DEFAULT_PURGE_AFTER_DAYS = 30;

    public enum DeleteOutcome {
        DELETED,
        CONFIRMATION_SENT
    }

    private final UserAccountRepository userRepository;
    private final AuthService authService;
    private final AccountPasswordLock passwordLock;
    private final AuthProperties properties;
    private final AuthTokenService tokenService;
    private final AuthRateLimiter rateLimiter;
    private final RefreshTokenStore refreshTokens;
    private final UsernameReservationStore usernameReservations;
    private final LoginAttemptLimiter loginLimiter;
    private final AccountMailer mailer;
    private final ApplicationEventPublisher eventPublisher;
    private final DefaultWorkspaceMembership defaultWorkspace;
    private final AccountNameScrubber nameScrubber;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final SuperOwners superOwners;
    private final WorkspaceCatalog workspaceCatalog;
    private final CollectorOrchestrator collector;
    private final int purgeAfterDays;

    @Autowired
    public AccountDeletionService(
            UserAccountRepository userRepository,
            AuthService authService,
            AccountPasswordLock passwordLock,
            AuthProperties properties,
            AuthTokenService tokenService,
            AuthRateLimiter rateLimiter,
            RefreshTokenStore refreshTokens,
            UsernameReservationStore usernameReservations,
            LoginAttemptLimiter loginLimiter,
            AccountMailer mailer,
            ApplicationEventPublisher eventPublisher,
            DefaultWorkspaceMembership defaultWorkspace,
            AccountNameScrubber nameScrubber,
            JdbcTemplate jdbc,
            TransactionTemplate transaction,
            SuperOwners superOwners,
            WorkspaceCatalog workspaceCatalog,
            CollectorOrchestrator collector,
            @Value("${faultlens.workspaces.purge-after-days:" + DEFAULT_PURGE_AFTER_DAYS + "}") int purgeAfterDays) {
        this.userRepository = userRepository;
        this.authService = authService;
        this.passwordLock = passwordLock;
        this.properties = properties;
        this.tokenService = tokenService;
        this.rateLimiter = rateLimiter;
        this.refreshTokens = refreshTokens;
        this.usernameReservations = usernameReservations;
        this.loginLimiter = loginLimiter;
        this.mailer = mailer;
        this.eventPublisher = eventPublisher;
        this.defaultWorkspace = defaultWorkspace;
        this.nameScrubber = nameScrubber;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.superOwners = superOwners;
        this.workspaceCatalog = workspaceCatalog;
        this.collector = collector;
        this.purgeAfterDays = Math.max(0, purgeAfterDays);
    }

    private static final String SELF_DELETION_REFUSED = "A super owner cannot delete the account: revoke the right "
            + "first with deploy/super-owner.sh";

    /**
     * Initiates self-service account deletion for {@code userId}. Deletes immediately when the
     * account has a password (after verifying it); sends a confirmation link for passwordless
     * accounts.
     */
    public DeleteOutcome requestDeletion(long userId, String password, String clientIp) {
        UserAccount user = userRepository.findById(userId)
                .filter(account -> !account.isDeleted())
                .orElseThrow(() -> new BadCredentialsException("User not found"));
        requireSelfManaged(user);
        superOwners.requireNotSuperOwner(userId, SELF_DELETION_REFUSED); // early: before a mail is sent

        if (user.hasPassword()) {
            String verifiedHash = user.getPassword();
            // Verify password outside any DB transaction so BCrypt never holds a DB lock.
            if (!authService.verifyCurrentPassword(user, password)) {
                throw new UnauthorizedException("Invalid credentials", "INVALID_CREDENTIALS");
            }
            retryOnNameClash(NAME_ATTEMPTS, attempt -> transaction.execute(status -> {
                UserAccount locked = lockForPasswordDeletion(userId, verifiedHash);
                anonymize(locked, lockDeletableWorkspaces(locked), attempt);
                return DeleteOutcome.DELETED;
            }));
            return DeleteOutcome.DELETED;
        }

        if (user.getActivatedAt() == null
                || user.getEmail() == null
                || user.getEmail().isBlank()
                || user.getEmailVerifiedAt() == null) {
            throw new FaultLensException(
                    "A verified e-mail address is required to confirm account deletion",
                    "EMAIL_NOT_VERIFIED");
        }
        if (!mailer.isConfigured()) {
            throw new ForbiddenException(
                    "Account deletion confirmation e-mail is currently unavailable",
                    "EMAIL_VERIFICATION_DISABLED");
        }
        rateLimiter.checkEmailConfirmIp(clientIp);
        rateLimiter.checkMailForEmail(user.getEmail());

        transaction.executeWithoutResult(status -> {
            UserAccount locked = lockForDeletion(userId)
                    .orElseThrow(() -> new BadCredentialsException("User not found"));
            // Refused now rather than after the click: the link would only fail later.
            lockDeletableWorkspaces(locked);
            String rawToken = tokenService.issue(userId, TokenType.ACCOUNT_DELETE);
            publishDeleteConfirmationSafely(locked.getEmail(), locked.getUsername(), rawToken, locked.getLocale());
        });
        return DeleteOutcome.CONFIRMATION_SENT;
    }

    /**
     * Public endpoint handler: confirms deletion of a passwordless account using a single-use
     * {@link TokenType#ACCOUNT_DELETE} token.
     */
    public void confirmDeletion(String rawToken, String clientIp) {
        rateLimiter.checkVerifyIp(clientIp);

        ConsumeResult peek = tokenService.inspect(rawToken, TokenType.ACCOUNT_DELETE);
        if (peek.status() == ConsumeStatus.EXPIRED) {
            throw new FaultLensException("Account deletion link has expired", "TOKEN_EXPIRED");
        }
        if (peek.status() != ConsumeStatus.VALID || peek.userId() == null) {
            throw invalidLink();
        }
        // Refused before the attempt is counted: the link stays valid for after the right is revoked.
        superOwners.requireNotSuperOwner(peek.userId(), SELF_DELETION_REFUSED);

        int maxAttempts = properties.getVerifyMaxAttemptsPerToken();
        OptionalInt reserved = tokenService.reserveAttempt(rawToken, TokenType.ACCOUNT_DELETE, maxAttempts);
        if (reserved.isEmpty()) {
            throw invalidLink();
        }

        long targetUserId = peek.userId();
        ConfirmOutcome outcome = retryOnNameClash(NAME_ATTEMPTS, attempt -> transaction.execute(status -> {
            UserAccount locked = lockForDeletion(targetUserId)
                    .filter(account -> account.getActivatedAt() != null)
                    .orElse(null);
            if (locked == null) {
                return ConfirmOutcome.INVALID_BURN;
            }
            List<WorkspaceMembership> workspaces = lockDeletableWorkspaces(locked);

            ConsumeResult consumed = tokenService.consumeDetailed(rawToken, TokenType.ACCOUNT_DELETE);
            if (consumed.status() == ConsumeStatus.EXPIRED) {
                throw new FaultLensException("Account deletion link has expired", "TOKEN_EXPIRED");
            }
            if (!consumed.isConsumed() || !Long.valueOf(targetUserId).equals(consumed.userId())) {
                throw invalidLink();
            }

            anonymize(locked, workspaces, attempt);
            return ConfirmOutcome.DELETED;
        }));

        if (outcome != ConfirmOutcome.DELETED) {
            tokenService.burn(rawToken, TokenType.ACCOUNT_DELETE);
            throw invalidLink();
        }
    }

    /**
     * Deletes and anonymizes an account on behalf of a platform administrator ({@code DELETE
     * /api/v1/platform/users/{id}}), reusing the lock order, workspace guards, sole-member
     * workspace soft-deletion, name scrubbing and fail-closed session revocation of self-deletion.
     */
    public void deleteByAdmin(long targetUserId, long actingAdminId) {
        retryOnNameClash(NAME_ATTEMPTS, attempt -> {
            transaction.executeWithoutResult(status -> {
                defaultWorkspace.lockAndVerifyActingAdmin(actingAdminId);
                UserAccount locked = userRepository.findByIdForUpdate(targetUserId)
                        .filter(account -> !account.isDeleted())
                        .orElseThrow(() -> new ResourceNotFoundException("User not found", "USER_NOT_FOUND"));
                if (locked.getId().equals(actingAdminId)) {
                    throw new FaultLensException("You cannot delete your own account", "CANNOT_DELETE_SELF");
                }
                superOwners.requireMayActOn(actingAdminId, targetUserId);
                List<WorkspaceMembership> workspaces = lockDeletableWorkspaces(locked, actingAdminId);
                defaultWorkspace.transferOwnershipIfNeeded(targetUserId, actingAdminId);
                anonymize(locked, workspaces, attempt);
            });
            return null;
        });
    }

    /**
     * Closes an account that a workspace manages, on behalf of one of its managers (P11 / 18): taking a
     * staff member out of its company ends the account, as no other workspace may have it. Same lock
     * order (default workspace, account row, the account's workspaces by id), anonymization, name
     * scrubbing and fail-closed session revocation as the other two paths, with the codes of an
     * administrator's deletion. {@code underLocks} runs once those locks are held: it re-checks that the
     * caller may remove the member and throws to refuse, so its answer holds until commit.
     *
     * @return {@code false}, having changed nothing, when the account is not (any more) managed by the
     *     workspace; the caller then ends the membership only
     * @throws ResourceNotFoundException {@code MEMBER_NOT_FOUND} when the account is gone
     */
    public boolean deleteManagedAccount(long targetUserId, long workspaceId, Runnable underLocks) {
        return Boolean.TRUE.equals(retryOnNameClash(NAME_ATTEMPTS, attempt -> transaction.execute(status -> {
            defaultWorkspace.lockDefaultWorkspace();
            UserAccount locked = userRepository.findByIdForUpdate(targetUserId)
                    .filter(account -> !account.isDeleted())
                    .orElseThrow(() -> new ResourceNotFoundException("Member not found", "MEMBER_NOT_FOUND"));
            if (!Long.valueOf(workspaceId).equals(locked.getManagedByWorkspaceId())) {
                return false;
            }
            List<WorkspaceMembership> workspaces = lockUserWorkspaces(targetUserId);
            underLocks.run();
            superOwners.requireNotSuperOwner(targetUserId,
                    "A super owner's account cannot be closed: revoke the right first with deploy/super-owner.sh");
            requireNotLastPlatformAdmin(locked, true);
            requireNoOrphanedWorkspace(targetUserId, workspaces, true, false);
            anonymize(locked, workspaces, attempt);
            return true;
        })));
    }

    /**
     * Closes an orphaned staff account whose managing company workspace is being permanently purged
     * (P11 / 23), reusing the exact lock order, anonymization, name scrubbing and fail-closed session
     * revocation of {@link #deleteManagedAccount}.
     *
     * <p>Accounts that belong to any other workspace (or are protected as a super owner or the last
     * live platform administrator) are not deleted: their {@code managed_by_workspace_id} is cleared
     * instead so they stay open as independent accounts.
     *
     * @return {@code true} if the account was anonymized and closed, {@code false} if it was already
     *     deleted, no longer managed by {@code purgedWorkspaceId}, the workspace is no longer eligible
     *     for purge (e.g. restored concurrently), or the account stayed open
     */
    public boolean deleteOrphanedStaffAccount(long targetUserId, long purgedWorkspaceId,
                                              Instant now, int defaultPurgeAfterDays) {
        return Boolean.TRUE.equals(retryOnNameClash(NAME_ATTEMPTS, attempt -> transaction.execute(status -> {
            jdbc.execute("SET LOCAL lock_timeout = '5s'");
            defaultWorkspace.lockDefaultWorkspace();
            UserAccount locked = userRepository.findByIdForUpdate(targetUserId)
                    .filter(account -> !account.isDeleted())
                    .orElse(null);
            if (locked == null || !Long.valueOf(purgedWorkspaceId).equals(locked.getManagedByWorkspaceId())) {
                return false;
            }
            Timestamp nowTs = Timestamp.from(now);
            Timestamp fallbackCutoff = Timestamp.from(now.minus(Duration.ofDays(defaultPurgeAfterDays)));
            List<Long> expired = jdbc.queryForList("""
                    SELECT id FROM workspaces
                     WHERE id = ?
                       AND id <> ?
                       AND deleted_at IS NOT NULL
                       AND (purge_after <= ? OR (purge_after IS NULL AND deleted_at <= ?))
                       FOR UPDATE
                    """, Long.class, purgedWorkspaceId, DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID,
                    nowTs, fallbackCutoff);
            if (expired.isEmpty()) {
                return false;
            }
            if (hasOtherWorkspaceMembership(targetUserId, purgedWorkspaceId)) {
                clearManagement(targetUserId, purgedWorkspaceId);
                return false;
            }
            if (superOwners.isSuperOwner(targetUserId)
                    || ((locked.isPlatformAdmin() || Roles.ADMIN.equals(locked.getRole()))
                            && !hasOtherPlatformAdmin(targetUserId))) {
                log.warn("Keeping protected staff account {} independent during purge of workspace {}",
                        targetUserId, purgedWorkspaceId);
                clearManagement(targetUserId, purgedWorkspaceId);
                return false;
            }
            anonymize(locked, List.of(), attempt);
            return true;
        })));
    }

    /**
     * Runs {@code work} (one deleting transaction) again when the anonymized name clashed with a
     * unique index (up to {@code attempts} tries, picking a suffixed name on subsequent tries) or
     * once on a transient lock/deadlock failure, keeping the current name attempt. Lock failures are
     * caught as their common parent {@link PessimisticLockingFailureException}: depending on the
     * translation path PostgreSQL's 40P01 / 55P03 arrive as {@link CannotAcquireLockException},
     * {@link DeadlockLoserDataAccessException} or the parent itself. Each attempt is a new
     * transaction, so nothing of the failed one remains.
     */
    static <T> T retryOnNameClash(int attempts, IntFunction<T> work) {
        int nameAttempt = 0;
        boolean retriedLock = false;
        for (;;) {
            try {
                return work.apply(nameAttempt);
            } catch (DuplicateKeyException clash) {
                if (nameAttempt + 1 >= attempts) {
                    throw clash;
                }
                nameAttempt++;
                log.warn("Anonymized username was taken; retrying deletion with another one (attempt {})",
                        nameAttempt + 1);
            } catch (PessimisticLockingFailureException lockFailure) {
                if (retriedLock) {
                    throw lockFailure;
                }
                retriedLock = true;
                log.warn("Account deletion hit a transient lock failure ({}); retrying once",
                        lockFailure.getClass().getSimpleName());
            }
        }
    }

    /**
     * Locks in the order of the class comment (default workspace, then the live account via JDBC)
     * and confirms the password hash has not changed since BCrypt ran outside the transaction.
     */
    private UserAccount lockForPasswordDeletion(long userId, String verifiedHash) {
        defaultWorkspace.lockDefaultWorkspace();
        AccountPasswordLock.CheckResult checked = passwordLock.lockAndVerifyHash(userId, verifiedHash);
        if (checked.isMissingOrDeleted()) {
            throw new BadCredentialsException("User not found");
        }
        if (!checked.matched()) {
            throw new UnauthorizedException("Invalid credentials", "INVALID_CREDENTIALS");
        }
        UserAccount locked = checked.user();
        requireSelfManaged(locked);
        // Still under the account's lock; a refusal rolls the transaction back.
        superOwners.requireNotSuperOwner(locked.getId(), SELF_DELETION_REFUSED);
        return locked;
    }

    /** Locks in the order of the class comment: the default workspace, then the live account. */
    private Optional<UserAccount> lockForDeletion(long userId) {
        defaultWorkspace.lockDefaultWorkspace();
        Optional<UserAccount> locked = userRepository.findByIdForUpdate(userId).filter(account -> !account.isDeleted());
        locked.ifPresent(AccountDeletionService::requireSelfManaged);
        // Still under the account's lock; a refusal rolls the transaction back and leaves a link untouched.
        locked.ifPresent(account -> superOwners.requireNotSuperOwner(account.getId(), SELF_DELETION_REFUSED));
        return locked;
    }

    /**
     * Locks the account's live workspaces and refuses the deletion if it would leave the
     * installation without an administrator, a workspace without an owner, or the default
     * workspace without a member. Runs after {@link #lockForDeletion}, so the answer holds until
     * commit.
     */
    private List<WorkspaceMembership> lockDeletableWorkspaces(UserAccount user) {
        return lockDeletableWorkspaces(user, null);
    }

    private List<WorkspaceMembership> lockDeletableWorkspaces(UserAccount user, Long actingAdminId) {
        boolean adminDelete = actingAdminId != null;
        requireNotLastPlatformAdmin(user, adminDelete);
        List<WorkspaceMembership> workspaces = lockUserWorkspaces(user.getId());
        // Default workspace ownership passes to the acting administrator before an admin deletion.
        requireNoOrphanedWorkspace(user.getId(), workspaces, adminDelete, adminDelete);
        return workspaces;
    }

    /** Refuses to delete the last platform administrator (codes of an admin deletion or of self-service). */
    private void requireNotLastPlatformAdmin(UserAccount user, boolean adminCodes) {
        if ((user.isPlatformAdmin() || Roles.ADMIN.equals(user.getRole())) && !hasOtherPlatformAdmin(user.getId())) {
            if (adminCodes) {
                throw new FaultLensException("At least one admin must remain", "LAST_ADMIN");
            }
            throw new ConflictException(
                    "The last platform administrator cannot delete their account", "LAST_PLATFORM_ADMIN");
        }
    }

    /**
     * Refuses a deletion that would leave a workspace with members but no owner, or the default
     * workspace without a member. Runs with the workspaces locked ({@link #lockUserWorkspaces}).
     */
    private void requireNoOrphanedWorkspace(long userId, List<WorkspaceMembership> workspaces, boolean adminCodes,
                                            boolean defaultOwnershipPasses) {
        List<WorkspaceRef> blocking = new ArrayList<>();
        for (WorkspaceMembership ws : workspaces) {
            boolean defaultWs = ws.id() == DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID;
            boolean others = hasOtherMembers(ws.id(), userId);
            if (defaultOwnershipPasses && defaultWs && "OWNER".equals(ws.role())) {
                continue;
            }
            if ("OWNER".equals(ws.role()) && others && !hasOtherOwners(ws.id(), userId)) {
                blocking.add(new WorkspaceRef(ws.slug(), ws.name()));
            } else if (!others && defaultWs) {
                throw new ConflictException(
                        "The default workspace needs another member before this account can be deleted",
                        "DEFAULT_WORKSPACE_OWNER");
            }
        }
        if (!blocking.isEmpty()) {
            blocking.sort(Comparator.comparing(WorkspaceRef::name).thenComparing(WorkspaceRef::slug));
            if (adminCodes) {
                throw new SoleOwnerException(blocking.stream().map(WorkspaceRef::name).toList());
            }
            throw new OwnershipTransferRequiredException(blocking);
        }
    }

    private void anonymize(UserAccount user, List<WorkspaceMembership> workspaces, int attempt) {
        long userId = user.getId();
        String formerEmail = user.getEmail();
        String formerUsername = user.getUsername();
        String formerLocale = user.getLocale();
        Instant now = Instant.now();
        Timestamp nowTs = Timestamp.from(now);
        Instant purgeAfter = now.plus(Duration.ofDays(purgeAfterDays));

        // Soft-delete workspaces where this user is the sole member (never the default one, see above).
        List<Long> affectedProjectIds = new ArrayList<>();
        List<Long> softDeletedWorkspaceIds = new ArrayList<>();
        for (WorkspaceMembership ws : workspaces) {
            if (ws.id() != DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID && !hasOtherMembers(ws.id(), userId)) {
                affectedProjectIds.addAll(jdbc.queryForList(
                        "SELECT id FROM projects WHERE workspace_id = ? AND deleted_at IS NULL", Long.class, ws.id()));
                workspaceCatalog.markWorkspaceDeleted(ws.id(), now, purgeAfter);
                workspaceCatalog.disableWorkspaceSources(ws.id());
                workspaceCatalog.revokePendingInvitations(ws.id(), now);
                softDeletedWorkspaceIds.add(ws.id());
            }
        }

        // Remove linked identities, open/existing tokens, pending registrations, memberships, and notification settings.
        jdbc.update("DELETE FROM user_identities WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM auth_tokens WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM pending_registrations WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM project_members WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM workspace_members WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM notification_settings WHERE user_id = ?", userId);
        // They hold the address the person accepted them with. Nothing else writes an accepted invitation.
        jdbc.update("DELETE FROM workspace_invitations WHERE accepted_by = ?", userId);

        // Anonymize the user row in place so FKs from comments/events/assignments stay intact.
        String anonymizedUsername = anonymizedUsername(userId, attempt);
        jdbc.update(
                """
                UPDATE users
                   SET deleted_at = ?,
                       username = ?,
                       email = NULL,
                       email_verified_at = NULL,
                       pending_email = NULL,
                       pending_email_requested_at = NULL,
                       password = NULL,
                       must_change_password = FALSE,
                       platform_admin = FALSE,
                       role = 'VIEWER',
                       managed_by_workspace_id = NULL
                 WHERE id = ?
                """,
                nowTs, anonymizedUsername, userId);
        nameScrubber.replaceStoredNames(userId, anonymizedUsername);

        // Revoke all sessions fail-closed inside the transaction.
        refreshTokens.revokeAllStrict(userId);

        // Evict alarm rules for soft-deleted workspaces and close live WebSocket sessions after commit.
        for (Long projectId : affectedProjectIds) {
            eventPublisher.publishEvent(new AlarmRulesChangedEvent(projectId));
        }
        eventPublisher.publishEvent(new MembershipChangedEvent(userId));

        // Release Redis username reservation, stop collector sources of soft-deleted workspaces,
        // and clear lockout counters strictly after commit.
        afterCommit(() -> {
            softDeletedWorkspaceIds.forEach(collector::stopWorkspaceSources);
            usernameReservations.release(formerUsername);
            loginLimiter.reset(userId, formerUsername);
            loginLimiter.reset(null, formerUsername);
            if (formerEmail != null && !formerEmail.isBlank()) {
                loginLimiter.reset(null, formerEmail);
            }
        });

        // Queue "account deleted" notice to former e-mail (delivered asynchronously AFTER_COMMIT).
        if (formerEmail != null && !formerEmail.isBlank()) {
            publishAccountDeletedSafely(formerEmail, formerUsername, formerLocale);
        }
    }

    private List<WorkspaceMembership> lockUserWorkspaces(long userId) {
        return jdbc.query(
                """
                SELECT w.id, w.slug, w.name, wm.role
                  FROM workspace_members wm
                  JOIN workspaces w ON w.id = wm.workspace_id AND w.deleted_at IS NULL
                 WHERE wm.user_id = ?
                 ORDER BY w.id
                   FOR UPDATE OF w
                """,
                (rs, row) -> new WorkspaceMembership(
                        rs.getLong("id"),
                        rs.getString("slug"),
                        rs.getString("name"),
                        rs.getString("role")),
                userId);
    }

    private boolean hasOtherPlatformAdmin(long userId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM users WHERE platform_admin AND deleted_at IS NULL AND id <> ?)",
                Boolean.class, userId));
    }

    private boolean hasOtherMembers(long workspaceId, long userId) {
        Boolean exists = jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM workspace_members WHERE workspace_id = ? AND user_id <> ?)",
                Boolean.class, workspaceId, userId);
        return Boolean.TRUE.equals(exists);
    }

    private boolean hasOtherOwners(long workspaceId, long userId) {
        Boolean exists = jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM workspace_members WHERE workspace_id = ? AND role = 'OWNER' AND user_id <> ?)",
                Boolean.class, workspaceId, userId);
        return Boolean.TRUE.equals(exists);
    }

    private boolean hasOtherWorkspaceMembership(long userId, long excludedWorkspaceId) {
        Boolean exists = jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM workspace_members WHERE user_id = ? AND workspace_id <> ?)",
                Boolean.class, userId, excludedWorkspaceId);
        return Boolean.TRUE.equals(exists);
    }

    private void clearManagement(long userId, long workspaceId) {
        jdbc.update("UPDATE users SET managed_by_workspace_id = NULL WHERE id = ? AND managed_by_workspace_id = ?",
                userId, workspaceId);
    }

    /**
     * {@code deleted-<id>}, or with a random suffix when an older account already holds it (or the
     * first attempt clashed, see {@link #retryOnNameClash}).
     */
    private String anonymizedUsername(long userId, int attempt) {
        String base = UsernamePolicy.DELETED_PREFIX + userId;
        boolean taken = attempt > 0 || Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM users WHERE id <> ? AND lower(username) = lower(?))",
                Boolean.class, userId, base));
        return taken ? base + "-" + UUID.randomUUID().toString().substring(0, 8) : base;
    }

    private static void requireSelfManaged(UserAccount user) {
        if (user.getManagedByWorkspaceId() != null) {
            throw new ForbiddenException(
                    "Workspace-managed accounts must be removed by a workspace administrator",
                    "ACCOUNT_MANAGED");
        }
    }

    private static FaultLensException invalidLink() {
        return new FaultLensException("Account deletion link is invalid or has already been used", "INVALID_TOKEN");
    }

    private void publishDeleteConfirmationSafely(String email, String username, String token, String locale) {
        try {
            mailer.sendAccountDeleteConfirmation(email, username, token, locale);
        } catch (RuntimeException ex) {
            log.error("Failed to queue account deletion confirmation e-mail (recipient={}, error={})",
                    AccountMailer.maskEmail(email), ex.getClass().getSimpleName());
        }
    }

    private void publishAccountDeletedSafely(String formerEmail, String formerUsername, String locale) {
        try {
            mailer.sendAccountDeleted(formerEmail, formerUsername, locale);
        } catch (RuntimeException ex) {
            log.error("Failed to queue account deleted notice (recipient={}, error={})",
                    AccountMailer.maskEmail(formerEmail), ex.getClass().getSimpleName());
        }
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

    private enum ConfirmOutcome {
        DELETED,
        INVALID_BURN
    }

    private record WorkspaceMembership(long id, String slug, String name, String role) {
    }
}
