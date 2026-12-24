package com.faultlens.api.account;

import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.security.Roles;
import com.faultlens.common.exception.ConflictException;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Makes an account that is active at once because a workspace brings it in: a staff account
 * ({@link StaffAccounts}, P11 / 18) or somebody who registers through an invitation (P11 / 19).
 *
 * <p>The rules for the name and the address are those of registration (task 13) and of an e-mail
 * change (task 17): the username policy; a name held by any account, or reserved in Redis for a
 * registration, is {@code 409 USERNAME_TAKEN}; an address held by an activated account (or one with a
 * membership) is {@code 409 EMAIL_TAKEN}, while a registration of the address that was never confirmed
 * gives way and is removed, together with its claim to its name. Both run under the advisory locks of
 * {@link AccountNameLocks}, as registration does ({@link #lockNames}).
 *
 * <p>The creating transaction holds the workspace's lock, for which others wait while they hold their
 * own account's row. It therefore never waits for a registration of somebody else: expired ones are
 * purged in a transaction of their own before it starts ({@link #prepare}), and the one that gives way
 * is removed only if nobody is busy with it, else the answer is {@code 409 CONCURRENT_CHANGE}
 * (ADR 0005, "Lock order").
 */
@Component
@RequiredArgsConstructor
public class AccountCreator {
    /** Checked and hashed outside the transaction, so BCrypt never holds a lock. */
    public record NewAccount(String username, String email, String passwordHash) {
    }

    private record Holder(long id, String username, boolean active) {
    }

    private final JdbcTemplate jdbc;
    private final UserAccountRepository repository;
    private final PasswordEncoder passwordEncoder;
    private final PendingAccountCleaner pendingAccountCleaner;
    private final UsernameReservationStore usernameReservations;

    /**
     * Normalizes and checks the username, the optional e-mail and the password, and hashes the password.
     * Then purges the expired registrations: they do not exist (task 13) and must not hold the name or the
     * address. Runs outside a transaction, so that the purge is committed at once. Inside the creating one
     * it would wait for other purges, or keep the removed rows locked, while the workspace is locked or
     * waited for; both can close a cycle of locks.
     *
     * @throws com.faultlens.common.exception.FaultLensException {@code INVALID_USERNAME},
     *     {@code RESERVED_USERNAME}, {@code INVALID_EMAIL}, {@code PASSWORD_TOO_SHORT} or {@code PASSWORD_TOO_LONG}
     */
    @Transactional(propagation = Propagation.NEVER)
    public NewAccount prepare(String username, String email, String password) {
        String name = UsernamePolicy.normalizeAndValidate(username);
        String address = EmailPolicy.normalize(email);
        PasswordPolicy.validate(password);
        NewAccount account = new NewAccount(name, address, passwordEncoder.encode(password));
        pendingAccountCleaner.purgeExpiredPending();
        return account;
    }

    /**
     * Takes the advisory locks of the name and the address ({@link AccountNameLocks}). The first lock of
     * the creating transaction, before the workspace's row: whoever holds a workspace or account lock
     * never waits for these, so the order cannot close a cycle.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockNames(NewAccount account) {
        AccountNameLocks.lock(jdbc, account.username(), account.email());
    }

    /**
     * Inserts the account: active, global role {@code VIEWER}, its address unverified, managed by nobody
     * and with a password it may keep, unless {@code kind} says otherwise. Runs in the caller's
     * transaction, which already holds {@link #lockNames} and then the workspace's row lock. Accounts
     * that hold the name or the address are only read, never waited for: a never-confirmed registration is
     * removed if its row is free, and live accounts (which deletions lock) are left alone.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UserAccount create(NewAccount account, Consumer<UserAccount.UserAccountBuilder> kind) {
        List<Holder> holders = holdersOf(account.email());
        boolean addressTaken = holders.stream().anyMatch(Holder::active);
        List<Holder> givingWay = addressTaken ? List.of() : holders;
        if (usernameHeldByOther(account.username(), givingWay)
                || usernameReservations.isReservedByOther(account.username(), account.email())) {
            throw new ConflictException("Username is already taken", "USERNAME_TAKEN");
        }
        if (addressTaken) {
            throw emailTaken();
        }
        givingWay.forEach(pending -> removePending(pending, account.email()));

        Instant now = Instant.now();
        UserAccount.UserAccountBuilder builder = UserAccount.builder()
                .username(account.username())
                .email(account.email())
                .password(account.passwordHash())
                .role(Roles.VIEWER)
                .platformAdmin(false)
                .mustChangePassword(false)
                .createdAt(now)
                .activatedAt(now);
        kind.accept(builder);
        try {
            return repository.saveAndFlush(builder.build());
        } catch (DataIntegrityViolationException ex) {
            throw UserAccountConflicts.toConflict(ex).orElseThrow(() -> ex);
        }
    }

    /** True when an account that counts holds the address, so {@link #create} would answer {@code EMAIL_TAKEN}. */
    public boolean isAddressHeld(String email) {
        return holdersOf(email).stream().anyMatch(Holder::active);
    }

    /** Who has the address as e-mail or as a legacy username; active: activated, or a member somewhere. */
    private List<Holder> holdersOf(String email) {
        if (email == null) {
            return List.of();
        }
        return jdbc.query("""
                SELECT u.id, u.username,
                       u.activated_at IS NOT NULL
                           OR EXISTS (SELECT 1 FROM workspace_members wm WHERE wm.user_id = u.id) AS active
                  FROM users u
                 WHERE (u.email IS NOT NULL AND lower(u.email) = lower(?)) OR lower(u.username) = lower(?)
                 ORDER BY u.id
                """, (rs, row) -> new Holder(rs.getLong("id"), rs.getString("username"), rs.getBoolean("active")),
                email, email);
    }

    /**
     * A name is taken by any account that has it as its username or as its e-mail address, except the
     * registrations that are about to be removed (the same person choosing the same name again).
     */
    private boolean usernameHeldByOther(String username, List<Holder> givingWay) {
        Long[] removed = givingWay.stream().map(Holder::id).toArray(Long[]::new);
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM users WHERE (lower(username) = "
                + "lower(?) OR (email IS NOT NULL AND lower(email) = lower(?))) AND NOT (id = ANY (?)))",
                Boolean.class, username, username, removed));
    }

    /**
     * Does not wait for a registration that is being confirmed, replaced or purged at this moment, which
     * could close a cycle of locks: the caller may try again. Only one that was confirmed keeps the address.
     */
    private void removePending(Holder pending, String email) {
        if (!pendingAccountCleaner.tryLock(pending.id())
                || !pendingAccountCleaner.deletePendingAndReleaseUsername(pending.id(), pending.username())) {
            throw isAddressHeld(email) ? emailTaken()
                    : new ConflictException("The e-mail address is being changed; try again", "CONCURRENT_CHANGE");
        }
    }

    private static ConflictException emailTaken() {
        return new ConflictException("Email is already in use", "EMAIL_TAKEN");
    }
}
