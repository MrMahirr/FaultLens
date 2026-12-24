package com.faultlens.api.service;

import com.faultlens.api.config.TenantAwareDataSource;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Replaces a deleted account's former username in the rows that store it next to the account's id
 * (P11 / 17): group assignee and resolver, comment author, timeline actor and the assignee of
 * ASSIGNED entries, API key and alarm rule creator. They get the account's anonymized name
 * ({@code deleted-<id>}), which nobody can choose ({@code UsernamePolicy.DELETED_PREFIX}).
 *
 * <p>Why not NULL: a group without a stored assignee counts as unassigned (search, assignment,
 * {@link AccountNames}), and a comment's author is NOT NULL. The responses never show the stored
 * name of a deleted account anyway: they read the account and answer {@code null} with
 * {@code *_deleted: true}. Rows that name the account only by a free-text name (no id) are not
 * touched: they cannot be told apart from another account of the same name.
 *
 * <p>Like {@link AccountGroupLocks} this is an operation of the platform across all projects, so
 * the single statement runs in system scope (ADR 0005). The groups are locked first, in the order
 * the processor's batch locks them, so the two wait for each other instead of deadlocking.
 */
@Component
@RequiredArgsConstructor
public class AccountNameScrubber {
    /**
     * One statement; each table is changed once, so no row is updated twice. The parameters are
     * plain values (not a joined row) so the planner can use the indexes on the id columns.
     */
    private static final String SCRUB = """
            WITH groups AS (
                UPDATE log_groups
                   SET assignee = CASE WHEN assignee_user_id = ? AND assignee IS NOT NULL THEN ? ELSE assignee END,
                       resolved_by = CASE WHEN resolved_by_user_id = ? AND resolved_by IS NOT NULL THEN ?
                                          ELSE resolved_by END
                 WHERE assignee_user_id = ? OR resolved_by_user_id = ?
                RETURNING 1),
            comments AS (
                UPDATE log_group_comments SET author = ? WHERE author_user_id = ? RETURNING 1),
            events AS (
                UPDATE log_group_events
                   SET actor = CASE WHEN actor_user_id = ? THEN ? ELSE actor END,
                       payload = CASE WHEN type = 'ASSIGNED' AND (payload->>'assignee_user_id')::bigint = ?
                                      THEN jsonb_set(payload, '{assignee}', to_jsonb(?::text)) ELSE payload END
                 WHERE actor_user_id = ?
                    OR (type = 'ASSIGNED' AND (payload->>'assignee_user_id')::bigint = ?)
                RETURNING 1),
            keys AS (
                UPDATE api_keys SET created_by = ? WHERE created_by_user_id = ? RETURNING 1),
            rules AS (
                UPDATE alarm_rules SET created_by = ? WHERE created_by_user_id = ? RETURNING 1)
            SELECT (SELECT count(*) FROM groups) + (SELECT count(*) FROM comments) + (SELECT count(*) FROM events)
                 + (SELECT count(*) FROM keys) + (SELECT count(*) FROM rules)
            """;

    private final AccountGroupLocks groupLocks;
    private final JdbcTemplate jdbc;

    /**
     * Writes {@code name} (the anonymized one) wherever account {@code id}'s former name is stored.
     * Must run in the transaction that anonymizes the account.
     *
     * @return the number of rows changed
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public long replaceStoredNames(long id, String name) {
        groupLocks.lockGroupsOf(id);
        return TenantAwareDataSource.queryAsSystemInTransaction(jdbc,
                "a deleted account's former name is stored in all projects", SCRUB, Long.class,
                id, name, id, name, id, id,     // groups
                name, id,                       // comments
                id, name, id, name, id, id,     // events
                name, id,                       // keys
                name, id).getFirst();           // rules
    }
}
