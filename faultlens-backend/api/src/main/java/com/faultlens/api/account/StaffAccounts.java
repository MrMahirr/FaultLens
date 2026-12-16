package com.faultlens.api.account;

import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.security.Roles;
import com.faultlens.common.exception.ConflictException;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Makes the account of a staff member of a company workspace (P11 / 18). The workspace that makes it
 * manages it ({@code users.managed_by_workspace_id}): it may reset its password, removing it closes the
 * account, the account may not delete itself or join another workspace.
 *
 * <p>The account is active at once (the company vouches for it, A5) and must replace its temporary
 * password at the first sign-in. A given e-mail address is not verified: the workspace typed it.
 *
 * <p>The rules for the name and the address are those of registration (task 13) and of an e-mail
 * change (task 17): the username policy; a name held by any account, or reserved in Redis for a
 * registration, is {@code 409 USERNAME_TAKEN}; an address held by an activated account (or one with a
 * membership) is {@code 409 EMAIL_TAKEN}, while a registration that was never confirmed gives way and
 * is removed. Both run under the advisory locks of {@link AccountNameLocks}, as registration does
 * ({@link #lockNames}).
 */
@Component
@RequiredArgsConstructor
public class StaffAccounts {
    /** Checked and hashed outside the transaction, so BCrypt never holds a lock. */
    public record NewStaff(String username, String email, String passwordHash) {
    }

    private record Holder(long id, String username, boolean active) {
    }

    private final JdbcTemplate jdbc;
    private final UserAccountRepository repository;
    private final PasswordEncoder passwordEncoder;
    private final PendingAccountCleaner pendingAccountCleaner;
    private final UsernameReservationStore usernameReservations;

    /**
     * Normalizes and checks the username, the optional e-mail and the temporary password, and hashes
     * the password.
     *
     * @throws com.faultlens.common.exception.FaultLensException {@code INVALID_USERNAME},
     *     {@code RESERVED_USERNAME}, {@code INVALID_EMAIL}, {@code PASSWORD_TOO_SHORT} or {@code PASSWORD_TOO_LONG}
     */
    public NewStaff prepare(String username, String email, String temporaryPassword) {
        String name = UsernamePolicy.normalizeAndValidate(username);
        String address = EmailPolicy.normalize(email);
        PasswordPolicy.validate(temporaryPassword);
        return new NewStaff(name, address, passwordEncoder.encode(temporaryPassword));
    }

    /**
     * Takes the advisory locks of the name and the address ({@link AccountNameLocks}). The first lock of
     * the creating transaction, before the workspace's row: whoever holds a workspace or account lock
     * never waits for these, so the order cannot close a cycle.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockNames(NewStaff staff) {
        AccountNameLocks.lock(jdbc, staff.username(), staff.email());
    }

    /**
     * Inserts the account, managed by {@code workspaceId}, and returns its id. Runs in the caller's
     * transaction, which already holds {@link #lockNames} and then the workspace's row lock. Accounts
     * that hold the name or the address are only read, never locked: a never-confirmed registration is
     * removed by one conditional statement, and live accounts (which deletions lock) are left alone.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public long create(NewStaff staff, long workspaceId) {
        // An expired registration does not exist (task 13): it must not hold the name or the address.
        pendingAccountCleaner.purgeExpiredPending();
        if (usernameHeld(staff.username()) || usernameReservations.isReservedByOther(staff.username(), staff.email())) {
            throw new ConflictException("Username is already taken", "USERNAME_TAKEN");
        }
        if (staff.email() != null) {
            releaseAddress(staff.email());
        }
        Instant now = Instant.now();
        UserAccount account = UserAccount.builder()
                .username(staff.username())
                .email(staff.email())
                .password(staff.passwordHash())
                .role(Roles.VIEWER)
                .platformAdmin(false)
                .mustChangePassword(true)
                .createdAt(now)
                .activatedAt(now)
                .emailVerifiedAt(null)
                .managedByWorkspaceId(workspaceId)
                .build();
        try {
            return repository.saveAndFlush(account).getId();
        } catch (DataIntegrityViolationException ex) {
            throw UserAccountConflicts.toConflict(ex).orElseThrow(() -> ex);
        }
    }

    /** A name is taken by any account that has it as its username or as its e-mail address. */
    private boolean usernameHeld(String username) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM users WHERE lower(username) = "
                + "lower(?) OR (email IS NOT NULL AND lower(email) = lower(?)))", Boolean.class, username, username));
    }

    /**
     * Makes the address free: {@code 409 EMAIL_TAKEN} if an account that counts holds it (as e-mail or
     * as a legacy username); registrations that were never confirmed are removed.
     */
    private void releaseAddress(String email) {
        List<Holder> holders = jdbc.query("""
                SELECT u.id, u.username,
                       u.activated_at IS NOT NULL
                           OR EXISTS (SELECT 1 FROM workspace_members wm WHERE wm.user_id = u.id) AS active
                  FROM users u
                 WHERE (u.email IS NOT NULL AND lower(u.email) = lower(?)) OR lower(u.username) = lower(?)
                 ORDER BY u.id
                """, (rs, row) -> new Holder(rs.getLong("id"), rs.getString("username"), rs.getBoolean("active")),
                email, email);
        if (holders.stream().anyMatch(Holder::active)) {
            throw emailTaken();
        }
        for (Holder pending : holders) {
            if (!pendingAccountCleaner.deletePendingAndReleaseUsername(pending.id(), pending.username())) {
                throw emailTaken();
            }
        }
    }

    private static ConflictException emailTaken() {
        return new ConflictException("Email is already in use", "EMAIL_TAKEN");
    }
}
