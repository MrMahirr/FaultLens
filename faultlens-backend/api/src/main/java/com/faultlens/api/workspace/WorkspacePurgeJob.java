package com.faultlens.api.workspace;

import com.faultlens.api.account.AccountDeletionService;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Permanently purges expired soft-deleted workspaces, soft-deleted projects in live workspaces,
 * orphaned staff accounts of purged company workspaces, and old expired/cancelled invitations
 * (P11 / 23).
 *
 * <p>Runs on the schema-owner maintenance datasource (like {@code LogRetentionJob} and
 * {@code LogPartitionMaintenance}) so {@code faultlens_app} keeps zero direct access to
 * {@code log_entries} and no {@code DELETE} privilege on {@code workspaces} or {@code projects}.
 * Staff account anonymization delegates to {@link AccountDeletionService} on the application pool so
 * every deletion rule (lock order, name scrubbing, fail-closed session revocation, audit notice) is
 * reused rather than duplicated.
 *
 * <ul>
 *   <li><b>Chunked &amp; resumable:</b> deletes child tables first in batches of
 *       {@code faultlens.purge.batch-size} (default {@value #DEFAULT_BATCH_SIZE}) per short
 *       transaction using {@code ctid} (partition by partition for {@code log_entries}, since
 *       {@code ctid} is only unique within a single physical partition). If interrupted mid-workspace,
 *       the {@code workspaces} row stays marked deleted and the next run finishes the remainder.</li>
 *   <li><b>Live-workspace guard &amp; restore-race safety:</b> every batch transaction acquires a
 *       non-blocking per-target advisory lock and re-locks the {@code workspaces} (or {@code projects})
 *       row {@code FOR UPDATE} with {@code deleted_at IS NOT NULL AND purge_after <= now}. On the
 *       first batch of a workspace purge, {@code purge_after} is sealed strictly before
 *       {@code deleted_at} so a clock-skewed {@code restore} can never resurrect a half-purged
 *       workspace; if {@code restore} wins the lock first, every purge batch observes
 *       {@code deleted_at IS NULL} and aborts without touching a single row.</li>
 *   <li><b>Error isolation &amp; safe logging:</b> one failing workspace or project is logged by id
 *       and exception class only and never blocks the remaining targets; summary logs record counts
 *       only (never names, e-mails, or log contents).</li>
 * </ul>
 */
@Slf4j
@Component
public class WorkspacePurgeJob {
    static final int DEFAULT_PURGE_AFTER_DAYS = 30;
    static final int DEFAULT_BATCH_SIZE = 10_000;
    static final int DEFAULT_INVITATION_RETENTION_DAYS = 30;
    static final String LOCK_TIMEOUT = "5s";
    private static final String SQLSTATE_UNDEFINED_TABLE = "42P01";
    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("^[a-z0-9_]+$");

    /** Child tables before {@code log_entries} (which has no project FK) and {@code log_groups}/{@code log_sources}. */
    private static final List<String> PRE_ENTRY_TABLES = List.of(
            "analyses",
            "log_group_comments",
            "log_group_events",
            "alarms",
            "alarm_rules",
            "api_keys");

    /** Tables deleted after {@code log_entries} and before {@code log_groups}. */
    private static final List<String> POST_ENTRY_PRE_GROUP_TABLES = List.of("deployments");

    /** Workspace-level platform tables deleted before the {@code workspaces} row itself. */
    private static final List<String> WORKSPACE_PLATFORM_TABLES = List.of(
            "workspace_invitations",
            "workspace_quota_notices",
            "workspace_members");

    private static final String LOG_ENTRY_PARTITIONS_SQL = """
            SELECT c.relname
              FROM pg_inherits i
              JOIN pg_class c ON c.oid = i.inhrelid
              JOIN pg_class p ON p.oid = i.inhparent
             WHERE p.relnamespace = 'public'::regnamespace
               AND p.relname = 'log_entries'
             ORDER BY c.relname
            """;

    private static final String CANDIDATE_WORKSPACES_SQL = """
            SELECT id
              FROM workspaces
             WHERE deleted_at IS NOT NULL
               AND id <> ?
               AND (purge_after <= ? OR (purge_after IS NULL AND deleted_at <= ?))
             ORDER BY id
            """;

    private static final String CANDIDATE_PROJECTS_SQL = """
            SELECT p.id
              FROM projects p
              JOIN workspaces w ON w.id = p.workspace_id
             WHERE p.deleted_at IS NOT NULL
               AND p.id <> ?
               AND p.deleted_at <= ?
               AND w.deleted_at IS NULL
             ORDER BY p.id
            """;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final AccountDeletionService accountDeletion;
    private final int purgeAfterDays;
    private final int batchSize;
    private final int invitationRetentionDays;
    private final Clock clock;

    @Autowired
    public WorkspacePurgeJob(
            @Qualifier("maintenance") DataSource maintenanceDataSource,
            AccountDeletionService accountDeletion,
            @Value("${faultlens.workspaces.purge-after-days:" + DEFAULT_PURGE_AFTER_DAYS + "}") int purgeAfterDays,
            @Value("${faultlens.purge.batch-size:" + DEFAULT_BATCH_SIZE + "}") int batchSize,
            @Value("${faultlens.purge.invitation-retention-days:" + DEFAULT_INVITATION_RETENTION_DAYS + "}")
            int invitationRetentionDays) {
        this(maintenanceDataSource, accountDeletion, purgeAfterDays, batchSize, invitationRetentionDays,
                Clock.systemUTC());
    }

    public WorkspacePurgeJob(
            DataSource maintenanceDataSource,
            AccountDeletionService accountDeletion,
            int purgeAfterDays,
            int batchSize,
            int invitationRetentionDays,
            Clock clock) {
        this.jdbc = new JdbcTemplate(maintenanceDataSource);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(maintenanceDataSource));
        this.accountDeletion = accountDeletion;
        this.purgeAfterDays = Math.max(0, purgeAfterDays);
        this.batchSize = Math.max(1, batchSize);
        this.invitationRetentionDays = Math.max(0, invitationRetentionDays);
        this.clock = clock;
    }

    public record PurgeSummary(
            int workspacesPurged,
            int projectsPurged,
            int staffAccountsDeleted,
            long tenantRowsDeleted,
            long invitationsDeleted,
            int failures) {
    }

    @Scheduled(initialDelayString = "${faultlens.purge.interval:PT1H}",
            fixedDelayString = "${faultlens.purge.interval:PT1H}")
    public void scheduledPurge() {
        try {
            runPurge();
        } catch (RuntimeException ex) {
            log.error("Workspace purge job failed (error={})", ex.getClass().getSimpleName());
        }
    }

    /**
     * Runs one full purge pass: expired soft-deleted workspaces, expired soft-deleted projects in live
     * workspaces, and expired/cancelled unaccepted invitations.
     */
    public PurgeSummary runPurge() {
        Instant now = Instant.now(clock);
        int workspacesPurged = 0;
        int projectsPurged = 0;
        int staffAccountsDeleted = 0;
        long tenantRowsDeleted = 0;
        long invitationsDeleted = 0;
        int failures = 0;

        Instant fallbackCutoff = now.minus(Duration.ofDays(purgeAfterDays));
        List<Long> workspaceIds = jdbc.queryForList(CANDIDATE_WORKSPACES_SQL, Long.class,
                DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID, Timestamp.from(now), Timestamp.from(fallbackCutoff));
        for (Long workspaceId : workspaceIds) {
            try {
                WorkspacePurgeResult result = purgeWorkspace(workspaceId, now);
                if (result.purged()) {
                    workspacesPurged++;
                }
                staffAccountsDeleted += result.staffAccountsDeleted();
                tenantRowsDeleted += result.rowsDeleted();
            } catch (RuntimeException ex) {
                failures++;
                log.error("Purging expired workspace {} failed; continuing with remaining targets (error={})",
                        workspaceId, ex.getClass().getSimpleName());
            }
        }

        List<Long> projectIds = jdbc.queryForList(CANDIDATE_PROJECTS_SQL, Long.class,
                DefaultWorkspaceMembership.DEFAULT_PROJECT_ID, Timestamp.from(fallbackCutoff));
        for (Long projectId : projectIds) {
            try {
                ProjectPurgeResult result = purgeLiveWorkspaceProject(projectId, fallbackCutoff);
                if (result.purged()) {
                    projectsPurged++;
                }
                tenantRowsDeleted += result.rowsDeleted();
            } catch (RuntimeException ex) {
                failures++;
                log.error("Purging expired project {} failed; continuing with remaining targets (error={})",
                        projectId, ex.getClass().getSimpleName());
            }
        }

        try {
            invitationsDeleted = purgeOldInvitations(now);
        } catch (RuntimeException ex) {
            failures++;
            log.error("Purging old invitations failed (error={})", ex.getClass().getSimpleName());
        }

        if (workspacesPurged > 0 || projectsPurged > 0 || staffAccountsDeleted > 0
                || tenantRowsDeleted > 0 || invitationsDeleted > 0 || failures > 0) {
            log.info("Workspace purge finished: workspaces={}, projects={}, staff_accounts={}, "
                            + "tenant_rows={}, invitations={}, failures={}",
                    workspacesPurged, projectsPurged, staffAccountsDeleted,
                    tenantRowsDeleted, invitationsDeleted, failures);
        }
        return new PurgeSummary(workspacesPurged, projectsPurged, staffAccountsDeleted,
                tenantRowsDeleted, invitationsDeleted, failures);
    }

    private WorkspacePurgeResult purgeWorkspace(long workspaceId, Instant now) {
        if (!sealWorkspaceForPurge(workspaceId, now)) {
            return WorkspacePurgeResult.SKIPPED;
        }

        int staffDeleted = 0;
        List<Long> staffIds = jdbc.queryForList(
                "SELECT id FROM users WHERE managed_by_workspace_id = ? AND deleted_at IS NULL ORDER BY id",
                Long.class, workspaceId);
        for (Long staffId : staffIds) {
            if (accountDeletion.deleteOrphanedStaffAccount(staffId, workspaceId, now, purgeAfterDays)) {
                staffDeleted++;
            }
        }

        // Clear any residual managed_by_workspace_id references (e.g. previously anonymized rows)
        // in ADR 0005 lock order (users by id, then workspaces) so concurrent instances cannot deadlock.
        if (!clearResidualStaffManagement(workspaceId, now)) {
            return new WorkspacePurgeResult(false, staffDeleted, 0);
        }

        // Delete every project's tenant rows using project_id-leading indexes (including V29's
        // idx_log_entries_project on every partition), then remove the project row. V28's composite
        // FKs (project_id, workspace_id) -> projects(id, workspace_id) guarantee zero rows remain in
        // all nine non-partitioned tenant tables once DELETE FROM projects succeeds, avoiding
        // unindexed workspace_id table scans.
        long rowsDeleted = 0;
        List<Long> projectIds = jdbc.queryForList(
                "SELECT id FROM projects WHERE workspace_id = ? AND id <> ? ORDER BY id",
                Long.class, workspaceId, DefaultWorkspaceMembership.DEFAULT_PROJECT_ID);
        for (Long projectId : projectIds) {
            BatchCount projectCount = purgeProjectDataUnderWorkspace(workspaceId, projectId, now);
            rowsDeleted += projectCount.deleted();
            if (projectCount.aborted()) {
                return new WorkspacePurgeResult(false, staffDeleted, rowsDeleted);
            }
            BatchCount projectRow = runCountInWorkspaceBatch(workspaceId, now, () -> jdbc.update(
                    "DELETE FROM projects WHERE id = ? AND workspace_id = ? AND id <> ?",
                    projectId, workspaceId, DefaultWorkspaceMembership.DEFAULT_PROJECT_ID));
            rowsDeleted += projectRow.deleted();
            if (projectRow.aborted()) {
                return new WorkspacePurgeResult(false, staffDeleted, rowsDeleted);
            }
        }

        // Defence in depth (M1): durably record users.joined_by_invitation before deleting the
        // workspace's workspace_invitations rows, following ADR 0005 lock order (users -> workspaces).
        if (!recordAcceptedInvitationsBeforePurge(workspaceId, now)) {
            return new WorkspacePurgeResult(false, staffDeleted, rowsDeleted);
        }

        for (String table : WORKSPACE_PLATFORM_TABLES) {
            BatchCount deleted = deleteAllChunks(table, "workspace_id", workspaceId,
                    () -> tryLockExpiredWorkspace(workspaceId, now));
            rowsDeleted += deleted.deleted();
            if (deleted.aborted()) {
                return new WorkspacePurgeResult(false, staffDeleted, rowsDeleted);
            }
        }

        Timestamp nowTs = Timestamp.from(now);
        Timestamp fallbackCutoff = Timestamp.from(now.minus(Duration.ofDays(purgeAfterDays)));
        BatchCount workspaceRow = runCountInWorkspaceBatch(workspaceId, now, () -> jdbc.update("""
                DELETE FROM workspaces
                 WHERE id = ?
                   AND id <> ?
                   AND deleted_at IS NOT NULL
                   AND (purge_after <= ? OR (purge_after IS NULL AND deleted_at <= ?))
                """, workspaceId, DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID, nowTs, fallbackCutoff));
        if (workspaceRow.aborted() || workspaceRow.deleted() == 0) {
            return new WorkspacePurgeResult(false, staffDeleted, rowsDeleted);
        }
        return new WorkspacePurgeResult(true, staffDeleted, rowsDeleted);
    }

    private ProjectPurgeResult purgeLiveWorkspaceProject(long projectId, Instant cutoff) {
        if (projectId == DefaultWorkspaceMembership.DEFAULT_PROJECT_ID) {
            return new ProjectPurgeResult(false, 0);
        }
        long rowsDeleted = 0;
        BatchCount data = purgeProjectTenantTables(
                projectId,
                () -> tryLockExpiredProject(projectId, cutoff));
        rowsDeleted += data.deleted();
        if (data.aborted()) {
            return new ProjectPurgeResult(false, rowsDeleted);
        }
        BatchCount members = deleteAllChunks("project_members", "project_id", projectId,
                () -> tryLockExpiredProject(projectId, cutoff));
        rowsDeleted += members.deleted();
        if (members.aborted()) {
            return new ProjectPurgeResult(false, rowsDeleted);
        }
        BatchCount projectRow = runCountInProjectBatch(projectId, cutoff, () -> jdbc.update("""
                DELETE FROM projects
                 WHERE id = ?
                   AND id <> ?
                   AND deleted_at IS NOT NULL
                   AND deleted_at <= ?
                """, projectId, DefaultWorkspaceMembership.DEFAULT_PROJECT_ID, Timestamp.from(cutoff)));
        if (projectRow.aborted() || projectRow.deleted() == 0) {
            return new ProjectPurgeResult(false, rowsDeleted);
        }
        return new ProjectPurgeResult(true, rowsDeleted);
    }

    private BatchCount purgeProjectDataUnderWorkspace(long workspaceId, long projectId, Instant now) {
        LockCheck lock = () -> tryLockExpiredWorkspace(workspaceId, now);
        BatchCount tenant = purgeProjectTenantTables(projectId, lock);
        if (tenant.aborted()) {
            return tenant;
        }
        BatchCount members = deleteAllChunks("project_members", "project_id", projectId, lock);
        return new BatchCount(tenant.deleted() + members.deleted(), members.aborted());
    }

    private BatchCount purgeProjectTenantTables(long projectId, LockCheck lock) {
        long total = 0;
        for (String table : PRE_ENTRY_TABLES) {
            BatchCount deleted = deleteAllChunks(table, "project_id", projectId, lock);
            total += deleted.deleted();
            if (deleted.aborted()) {
                return new BatchCount(total, true);
            }
        }

        BatchCount entries = deleteLogEntriesByProject(projectId, lock);
        total += entries.deleted();
        if (entries.aborted()) {
            return new BatchCount(total, true);
        }

        for (String table : POST_ENTRY_PRE_GROUP_TABLES) {
            BatchCount deleted = deleteAllChunks(table, "project_id", projectId, lock);
            total += deleted.deleted();
            if (deleted.aborted()) {
                return new BatchCount(total, true);
            }
        }

        // Break self-references (log_groups.merged_into_id) before deleting log_groups in chunks.
        BatchCount unmerged = clearMergedGroupsInChunks(projectId, lock);
        if (unmerged.aborted()) {
            return new BatchCount(total, true);
        }

        BatchCount groups = deleteAllChunks("log_groups", "project_id", projectId, lock);
        total += groups.deleted();
        if (groups.aborted()) {
            return new BatchCount(total, true);
        }

        BatchCount sources = deleteAllChunks("log_sources", "project_id", projectId, lock);
        total += sources.deleted();
        return new BatchCount(total, sources.aborted());
    }

    /**
     * Deletes rows from {@code log_entries} one physical partition at a time by {@code project_id}
     * (served by V29's {@code idx_log_entries_project}) so {@code ctid} is strictly unique within each
     * heap table and PostgreSQL never performs an unindexed scan.
     */
    private BatchCount deleteLogEntriesByProject(long projectId, LockCheck lock) {
        long total = 0;
        List<String> partitions = jdbc.queryForList(LOG_ENTRY_PARTITIONS_SQL, String.class);
        for (String partition : partitions) {
            if (!SAFE_IDENTIFIER.matcher(partition).matches()) {
                log.warn("Skipping unexpected log_entries child relation name");
                continue;
            }
            while (true) {
                int deleted;
                try {
                    deleted = executeChunk(lock, () -> deletePartitionChunk(partition, "project_id", projectId, batchSize));
                } catch (DataAccessException ex) {
                    if (isUndefinedTable(ex)) {
                        // Partition was dropped concurrently by LogPartitionMaintenance.
                        break;
                    }
                    throw ex;
                }
                if (deleted < 0) {
                    return new BatchCount(total, true);
                }
                total += deleted;
                if (deleted < batchSize) {
                    break;
                }
            }
        }
        return new BatchCount(total, false);
    }

    private BatchCount clearMergedGroupsInChunks(long projectId, LockCheck lock) {
        String sql = "UPDATE log_groups SET merged_into_id = NULL WHERE project_id = ? "
                + "AND merged_into_id IS NOT NULL AND ctid IN ("
                + "SELECT ctid FROM log_groups WHERE project_id = ? AND merged_into_id IS NOT NULL LIMIT ?)";
        while (true) {
            int updated = executeChunk(lock, () -> jdbc.update(sql, projectId, projectId, batchSize));
            if (updated < 0) {
                return new BatchCount(0, true);
            }
            if (updated < batchSize) {
                return new BatchCount(0, false);
            }
        }
    }

    /**
     * Clears any remaining {@code users.managed_by_workspace_id} pointers to {@code workspaceId} in
     * chunks while strictly obeying ADR 0005 lock order: lock {@code users} in ascending {@code id}
     * order BEFORE locking {@code workspaces(workspaceId)} under the non-blocking purge advisory lock.
     */
    private boolean clearResidualStaffManagement(long workspaceId, Instant now) {
        while (true) {
            Integer updated = transaction.execute(status -> {
                if (!tryAdvisoryLock("faultlens:workspace-purge:ws:" + workspaceId)) {
                    return -1;
                }
                setLocalLockTimeout();
                List<Long> userIds = jdbc.queryForList(
                        "SELECT id FROM users WHERE managed_by_workspace_id = ? ORDER BY id LIMIT ? FOR UPDATE",
                        Long.class, workspaceId, batchSize);
                if (!lockExpiredWorkspaceRow(workspaceId, now)) {
                    return -1;
                }
                if (userIds.isEmpty()) {
                    return 0;
                }
                return jdbc.update(
                        "UPDATE users SET managed_by_workspace_id = NULL WHERE id = ANY (?) AND managed_by_workspace_id = ?",
                        (Object) userIds.toArray(Long[]::new), workspaceId);
            });
            if (updated == null || updated < 0) {
                return false;
            }
            if (updated < batchSize) {
                return true;
            }
        }
    }

    /**
     * Records {@code users.joined_by_invitation = true} for any live account that accepted an
     * invitation to {@code workspaceId} before those invitation rows are deleted, obeying ADR 0005
     * lock order ({@code users} in ascending {@code id} order, then {@code workspaces(workspaceId)}).
     */
    private boolean recordAcceptedInvitationsBeforePurge(long workspaceId, Instant now) {
        while (true) {
            Integer updated = transaction.execute(status -> {
                if (!tryAdvisoryLock("faultlens:workspace-purge:ws:" + workspaceId)) {
                    return -1;
                }
                setLocalLockTimeout();
                List<Long> userIds = jdbc.queryForList("""
                        SELECT u.id
                          FROM users u
                         WHERE NOT u.joined_by_invitation
                           AND u.deleted_at IS NULL
                           AND EXISTS (
                               SELECT 1
                                 FROM workspace_invitations i
                                WHERE i.workspace_id = ?
                                  AND i.accepted_by = u.id
                           )
                         ORDER BY u.id
                         LIMIT ?
                           FOR UPDATE OF u
                        """, Long.class, workspaceId, batchSize);
                if (!lockExpiredWorkspaceRow(workspaceId, now)) {
                    return -1;
                }
                if (userIds.isEmpty()) {
                    return 0;
                }
                return jdbc.update(
                        "UPDATE users SET joined_by_invitation = true WHERE id = ANY (?)",
                        (Object) userIds.toArray(Long[]::new));
            });
            if (updated == null || updated < 0) {
                return false;
            }
            if (updated < batchSize) {
                return true;
            }
        }
    }

    private BatchCount deleteAllChunks(String table, String scopeColumn, long scopeId, LockCheck lock) {
        long total = 0;
        while (true) {
            int deleted = executeChunk(lock, () -> deleteTableChunk(table, scopeColumn, scopeId, batchSize));
            if (deleted < 0) {
                return new BatchCount(total, true);
            }
            total += deleted;
            if (deleted < batchSize) {
                return new BatchCount(total, false);
            }
        }
    }

    /**
     * Deletes expired and cancelled unaccepted invitations older than {@code invitationRetentionDays}.
     * NEVER touches rows where {@code accepted_at IS NOT NULL}: {@link DefaultWorkspaceMembership}
     * relies on accepted invitations of live accounts to keep them unmanaged by the default workspace.
     */
    private long purgeOldInvitations(Instant now) {
        Timestamp cutoff = Timestamp.from(now.minus(Duration.ofDays(invitationRetentionDays)));
        long total = 0;
        while (true) {
            Integer deleted = transaction.execute(status -> {
                if (!tryAdvisoryLock("faultlens:invitation-purge")) {
                    return -1;
                }
                setLocalLockTimeout();
                return jdbc.update("""
                        DELETE FROM workspace_invitations
                         WHERE accepted_at IS NULL
                           AND (
                               (revoked_at IS NOT NULL AND revoked_at <= ?)
                               OR (revoked_at IS NULL AND expires_at <= ?)
                           )
                           AND ctid IN (
                               SELECT ctid FROM workspace_invitations
                                WHERE accepted_at IS NULL
                                  AND (
                                      (revoked_at IS NOT NULL AND revoked_at <= ?)
                                      OR (revoked_at IS NULL AND expires_at <= ?)
                                  )
                                LIMIT ?
                           )
                        """, cutoff, cutoff, cutoff, cutoff, batchSize);
            });
            if (deleted == null || deleted < 0) {
                break;
            }
            total += deleted;
            if (deleted < batchSize) {
                break;
            }
        }
        return total;
    }

    /** Hook for testing chunked deletion and mid-purge interruption/resume. */
    protected int deleteTableChunk(String table, String scopeColumn, long scopeId, int limit) {
        String sql = "DELETE FROM " + table + " WHERE " + scopeColumn + " = ? AND ctid IN ("
                + "SELECT ctid FROM " + table + " WHERE " + scopeColumn + " = ? LIMIT ?)";
        return jdbc.update(sql, scopeId, scopeId, limit);
    }

    /** Hook for testing partitioned {@code log_entries} chunk deletion. */
    protected int deletePartitionChunk(String partition, String scopeColumn, long scopeId, int limit) {
        String quoted = "\"" + partition + "\"";
        String sql = "DELETE FROM " + quoted + " WHERE " + scopeColumn + " = ? AND ctid IN ("
                + "SELECT ctid FROM " + quoted + " WHERE " + scopeColumn + " = ? LIMIT ?)";
        return jdbc.update(sql, scopeId, scopeId, limit);
    }

    /**
     * Acquires the workspace lock on the first purge step and seals {@code purge_after} strictly
     * before {@code deleted_at} so a concurrent restore with clock skew can never resurrect a
     * partially purged workspace.
     */
    private boolean sealWorkspaceForPurge(long workspaceId, Instant now) {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            if (!tryLockExpiredWorkspace(workspaceId, now)) {
                return false;
            }
            jdbc.update("""
                    UPDATE workspaces
                       SET purge_after = LEAST(
                               COALESCE(purge_after, deleted_at - INTERVAL '1 second'),
                               deleted_at - INTERVAL '1 second')
                     WHERE id = ?
                       AND (purge_after IS NULL OR purge_after >= deleted_at)
                    """, workspaceId);
            return true;
        }));
    }

    private BatchCount runCountInWorkspaceBatch(long workspaceId, Instant now, IntWork work) {
        int count = executeChunk(() -> tryLockExpiredWorkspace(workspaceId, now), work);
        return count < 0 ? new BatchCount(0, true) : new BatchCount(count, false);
    }

    private BatchCount runCountInProjectBatch(long projectId, Instant cutoff, IntWork work) {
        int count = executeChunk(() -> tryLockExpiredProject(projectId, cutoff), work);
        return count < 0 ? new BatchCount(0, true) : new BatchCount(count, false);
    }

    private int executeChunk(LockCheck lock, IntWork work) {
        Integer result = transaction.execute(status -> {
            if (!lock.acquire()) {
                return -1;
            }
            return work.run();
        });
        return result == null ? -1 : result;
    }

    private boolean tryLockExpiredWorkspace(long workspaceId, Instant now) {
        if (workspaceId == DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID) {
            return false;
        }
        if (!tryAdvisoryLock("faultlens:workspace-purge:ws:" + workspaceId)) {
            return false;
        }
        setLocalLockTimeout();
        return lockExpiredWorkspaceRow(workspaceId, now);
    }

    private boolean lockExpiredWorkspaceRow(long workspaceId, Instant now) {
        if (workspaceId == DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID) {
            return false;
        }
        Timestamp nowTs = Timestamp.from(now);
        Timestamp fallbackCutoff = Timestamp.from(now.minus(Duration.ofDays(purgeAfterDays)));
        List<Long> locked = jdbc.queryForList("""
                SELECT id
                  FROM workspaces
                 WHERE id = ?
                   AND id <> ?
                   AND deleted_at IS NOT NULL
                   AND (purge_after <= ? OR (purge_after IS NULL AND deleted_at <= ?))
                   FOR UPDATE
                """, Long.class, workspaceId, DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID,
                nowTs, fallbackCutoff);
        return !locked.isEmpty();
    }

    private boolean tryLockExpiredProject(long projectId, Instant cutoff) {
        if (projectId == DefaultWorkspaceMembership.DEFAULT_PROJECT_ID) {
            return false;
        }
        if (!tryAdvisoryLock("faultlens:project-purge:" + projectId)) {
            return false;
        }
        setLocalLockTimeout();
        List<Long> locked = jdbc.queryForList("""
                SELECT p.id
                  FROM projects p
                  JOIN workspaces w ON w.id = p.workspace_id
                 WHERE p.id = ?
                   AND p.id <> ?
                   AND p.deleted_at IS NOT NULL
                   AND p.deleted_at <= ?
                   AND w.deleted_at IS NULL
                   FOR UPDATE OF p
                """, Long.class, projectId, DefaultWorkspaceMembership.DEFAULT_PROJECT_ID, Timestamp.from(cutoff));
        return !locked.isEmpty();
    }

    private boolean tryAdvisoryLock(String lockKey) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT pg_try_advisory_xact_lock(hashtext(?))", Boolean.class, lockKey));
    }

    private void setLocalLockTimeout() {
        jdbc.execute("SET LOCAL lock_timeout = '" + LOCK_TIMEOUT + "'");
    }

    private static boolean isUndefinedTable(Throwable ex) {
        Throwable cursor = ex;
        while (cursor != null) {
            if (cursor instanceof SQLException sql && SQLSTATE_UNDEFINED_TABLE.equals(sql.getSQLState())) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    @FunctionalInterface
    private interface LockCheck {
        boolean acquire();
    }

    @FunctionalInterface
    private interface IntWork {
        int run();
    }

    private record BatchCount(long deleted, boolean aborted) {
    }

    private record WorkspacePurgeResult(boolean purged, int staffAccountsDeleted, long rowsDeleted) {
        static final WorkspacePurgeResult SKIPPED = new WorkspacePurgeResult(false, 0, 0);
    }

    private record ProjectPurgeResult(boolean purged, long rowsDeleted) {
    }
}
