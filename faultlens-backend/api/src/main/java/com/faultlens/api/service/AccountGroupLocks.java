package com.faultlens.api.service;

import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Locks the log groups that deleting an account changes: {@code ON DELETE SET NULL} clears
 * assignee_user_id and resolved_by_user_id in whatever order PostgreSQL finds the rows, while a log
 * batch locks its groups by fingerprint. Taking the locks in the batch's order first means the two
 * wait for each other instead of deadlocking.
 *
 * <p>Deliberately without a project (P11 / 7): deleting an account is an operation of the platform and
 * reaches the account's groups in all projects. That is why it is not in a repository of project data.
 * The caller has to be in the system scope before its transaction starts: in any other one the
 * database shows no such group, and the lock would be skipped without a word.
 */
@Component
@RequiredArgsConstructor
public class AccountGroupLocks {
    /** The project only decides between equal fingerprints, so that two deletions agree as well. */
    private static final String LOCK = """
            SELECT id FROM log_groups
             WHERE assignee_user_id = ? OR resolved_by_user_id = ?
             ORDER BY fingerprint, project_id
               FOR UPDATE
            """;

    private final JdbcTemplate jdbc;

    /** Held until the end of the caller's transaction, which must delete the account. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockGroupsOf(long userId) {
        TenantScope scope = TenantContext.current();
        if (scope == null || !scope.system()) {
            throw new IllegalStateException("The groups of an account can only be locked in the system scope");
        }
        jdbc.query(LOCK, rs -> { }, userId, userId);
    }
}
