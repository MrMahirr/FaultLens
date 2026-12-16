package com.faultlens.api.account;

import java.sql.Timestamp;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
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

    /** Deletes expired pending accounts past {@code created_at + unverifiedAccountTtl}. */
    public int purgeExpiredPending() {
        return jdbc.update(
                "DELETE FROM users u WHERE u.activated_at IS NULL AND u.deleted_at IS NULL AND u.created_at <= ? "
                        + "AND NOT EXISTS (SELECT 1 FROM workspace_members wm WHERE wm.user_id = u.id)",
                Timestamp.from(pendingAccounts.cutoff()));
    }
}
