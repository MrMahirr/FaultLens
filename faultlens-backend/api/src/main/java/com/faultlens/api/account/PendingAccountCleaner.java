package com.faultlens.api.account;

import java.sql.Timestamp;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Shared deletion path for never-activated (pending) registration accounts, reused by
 * {@link RegistrationService} and {@link com.faultlens.api.oauth.GoogleAccountLinker} so both
 * guard against deleting an activated account or one with workspace memberships and clean up
 * Redis username reservations consistently.
 */
@Component
@RequiredArgsConstructor
public class PendingAccountCleaner {
    private final JdbcTemplate jdbc;
    private final PendingAccountPolicy pendingAccounts;
    private final UsernameReservationStore usernameReservations;

    /**
     * Deletes a never-activated pending user row if it is still unactivated and has no workspace
     * memberships. Cascading foreign keys remove its pending metadata and tokens.
     *
     * @return {@code true} if the pending row was deleted
     */
    public boolean deletePendingRow(long userId) {
        int deleted = jdbc.update(
                "DELETE FROM users WHERE id = ? AND activated_at IS NULL AND deleted_at IS NULL "
                        + "AND NOT EXISTS (SELECT 1 FROM workspace_members wm WHERE wm.user_id = users.id)",
                userId);
        return deleted > 0;
    }

    /**
     * Deletes a never-activated pending user row and releases any Redis username reservation for
     * its username strictly after the enclosing transaction commits (or immediately when no
     * transaction synchronization is active).
     */
    public boolean deletePendingAndReleaseUsername(long userId, String username) {
        boolean deleted = deletePendingRow(userId);
        if (deleted && username != null && !username.isBlank()) {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        usernameReservations.release(username);
                    }
                });
            } else {
                usernameReservations.release(username);
            }
        }
        return deleted;
    }

    /**
     * Locks a row without waiting for it, so that {@link #deletePendingAndReleaseUsername} will not wait
     * either: for callers that hold a lock others wait for.
     *
     * @return {@code false} when the row is gone or somebody else is busy with it
     */
    public boolean tryLock(long userId) {
        return !jdbc.queryForList("SELECT id FROM users WHERE id = ? FOR UPDATE SKIP LOCKED", Long.class, userId).isEmpty();
    }

    /**
     * Deletes expired pending accounts past {@code created_at + unverifiedAccountTtl}: they do not exist
     * any more (task 13) and must not hold a name or an address. Call it before the transaction that needs
     * them gone, never inside one: it locks registrations of strangers, for which an e-mail change waits
     * while it holds its own account. Committed at once, the purge never holds them while it waits for an
     * account or a workspace (ADR 0005, "Workspace invitations", Locks).
     */
    @Transactional(propagation = Propagation.NEVER)
    public int purgeExpiredPending() {
        return jdbc.update(
                "DELETE FROM users u WHERE u.activated_at IS NULL AND u.deleted_at IS NULL AND u.created_at <= ? "
                        + "AND NOT EXISTS (SELECT 1 FROM workspace_members wm WHERE wm.user_id = u.id)",
                Timestamp.from(pendingAccounts.cutoff()));
    }
}
