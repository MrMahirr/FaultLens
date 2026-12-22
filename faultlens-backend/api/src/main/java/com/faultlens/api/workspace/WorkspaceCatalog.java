package com.faultlens.api.workspace;

import com.faultlens.api.config.TenantAwareDataSource;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Reads and writes the rows of workspaces and projects themselves (P11 / 11, 23). Plain SQL with named
 * columns: the application's role may write exactly these columns (V34, V39, V45, V49), and an entity
 * update would write all of them.
 */
@Repository
@RequiredArgsConstructor
public class WorkspaceCatalog {
    /** Maximum wait for a workspace row lock during restore so callers never hang behind a purge batch. */
    static final String RESTORE_LOCK_TIMEOUT = "5s";

    /** A live workspace, as far as management needs it. */
    record WorkspaceRow(String slug, String name, WorkspaceType type) {
    }

    /** A workspace locked regardless of deleted state, for restore and deleted-workspace listing. */
    record DeletedWorkspaceRow(long id, String slug, String name, WorkspaceType type,
                               Instant deletedAt, Instant purgeAfter) {
    }

    /** A live project, as far as management needs it. */
    record ProjectRow(long id, long workspaceId, String slug, String name) {
    }

    private final JdbcTemplate jdbc;

    boolean workspaceSlugTaken(String slug) {
        return exists("SELECT EXISTS (SELECT 1 FROM workspaces WHERE slug = ?)", slug);
    }

    boolean projectSlugTaken(long workspaceId, String slug) {
        return exists("SELECT EXISTS (SELECT 1 FROM projects WHERE workspace_id = ? AND slug = ? "
                + "AND deleted_at IS NULL)", workspaceId, slug);
    }

    long insertWorkspace(String slug, String name) {
        return jdbc.queryForObject(
                "INSERT INTO workspaces (slug, name, type) VALUES (?, ?, 'COMPANY') RETURNING id", Long.class, slug, name);
    }

    /**
     * Attempts to insert a workspace with the given type; returns empty when {@code slug} raced
     * with another transaction so callers can pick the next free slug inside the same transaction.
     */
    Optional<Long> tryInsertWorkspace(String slug, String name, WorkspaceType type) {
        return jdbc.query(
                "INSERT INTO workspaces (slug, name, type) VALUES (?, ?, ?) "
                        + "ON CONFLICT (slug) DO NOTHING RETURNING id",
                (rs, row) -> rs.getLong("id"), slug, name, type.name()).stream().findFirst();
    }

    void insertMember(long workspaceId, long userId, WorkspaceRole role) {
        jdbc.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, ?)",
                workspaceId, userId, role.name());
    }

    /** Locks the live workspace row until the end of the transaction: managers of one workspace take turns. */
    Optional<WorkspaceRow> lockWorkspace(long workspaceId) {
        return jdbc.query("SELECT slug, name, type FROM workspaces WHERE id = ? AND deleted_at IS NULL FOR UPDATE",
                (rs, row) -> new WorkspaceRow(rs.getString("slug"), rs.getString("name"),
                        WorkspaceType.valueOf(rs.getString("type"))), workspaceId)
                .stream().findFirst();
    }

    /**
     * Locks a soft-deleted workspace that is still within its restore window and owned by
     * {@code ownerUserId}. Non-matching rows (live workspaces, workspaces of other tenants, expired
     * windows) are filtered out before {@code FOR UPDATE OF w}, so a caller never locks a workspace
     * they do not own or learn existence by timing. Sets a bounded {@code lock_timeout} so restore
     * never hangs behind a long-running purge batch.
     */
    Optional<DeletedWorkspaceRow> lockRestorableWorkspace(long workspaceId, long ownerUserId,
                                                          Instant now, int defaultPurgeAfterDays) {
        jdbc.execute("SET LOCAL lock_timeout = '" + RESTORE_LOCK_TIMEOUT + "'");
        Timestamp nowTs = Timestamp.from(now);
        Timestamp fallbackCutoff = Timestamp.from(now.minus(Duration.ofDays(defaultPurgeAfterDays)));
        return jdbc.query("""
                SELECT w.id, w.slug, w.name, w.type, w.deleted_at, w.purge_after
                  FROM workspaces w
                 WHERE w.id = ?
                   AND w.deleted_at IS NOT NULL
                   AND (w.purge_after > ? OR (w.purge_after IS NULL AND w.deleted_at > ?))
                   AND EXISTS (
                       SELECT 1
                         FROM workspace_members wm
                        WHERE wm.workspace_id = w.id
                          AND wm.user_id = ?
                          AND wm.role = ?
                   )
                   FOR UPDATE OF w
                """, (rs, row) -> {
            Timestamp deletedAt = rs.getTimestamp("deleted_at");
            Timestamp purgeAfter = rs.getTimestamp("purge_after");
            return new DeletedWorkspaceRow(
                    rs.getLong("id"),
                    rs.getString("slug"),
                    rs.getString("name"),
                    WorkspaceType.valueOf(rs.getString("type")),
                    deletedAt == null ? null : deletedAt.toInstant(),
                    purgeAfter == null ? null : purgeAfter.toInstant());
        }, workspaceId, nowTs, fallbackCutoff, ownerUserId, WorkspaceRole.OWNER.name()).stream().findFirst();
    }

    List<Long> memberUserIds(long workspaceId) {
        return jdbc.queryForList("SELECT user_id FROM workspace_members WHERE workspace_id = ? ORDER BY user_id",
                Long.class, workspaceId);
    }

    List<Long> liveProjectIds(long workspaceId) {
        return jdbc.queryForList("SELECT id FROM projects WHERE workspace_id = ? AND deleted_at IS NULL ORDER BY id",
                Long.class, workspaceId);
    }

    List<DeletedWorkspaceRow> listRestorableDeletedOwnedBy(long userId, Instant now, int defaultPurgeAfterDays) {
        Timestamp nowTs = Timestamp.from(now);
        Timestamp fallbackCutoff = Timestamp.from(now.minus(Duration.ofDays(defaultPurgeAfterDays)));
        return jdbc.query("""
                SELECT w.id, w.slug, w.name, w.type, w.deleted_at,
                       COALESCE(w.purge_after, w.deleted_at + make_interval(days => ?)) AS effective_purge_after
                  FROM workspaces w
                  JOIN workspace_members wm ON wm.workspace_id = w.id
                 WHERE wm.user_id = ?
                   AND wm.role = ?
                   AND w.deleted_at IS NOT NULL
                   AND (w.purge_after > ? OR (w.purge_after IS NULL AND w.deleted_at > ?))
                 ORDER BY w.deleted_at DESC, w.id DESC
                """, (rs, row) -> new DeletedWorkspaceRow(
                rs.getLong("id"),
                rs.getString("slug"),
                rs.getString("name"),
                WorkspaceType.valueOf(rs.getString("type")),
                rs.getTimestamp("deleted_at").toInstant(),
                rs.getTimestamp("effective_purge_after").toInstant()),
                defaultPurgeAfterDays, userId, WorkspaceRole.OWNER.name(), nowTs, fallbackCutoff);
    }

    void updateWorkspace(long workspaceId, String slug, String name) {
        jdbc.update("UPDATE workspaces SET slug = ?, name = ? WHERE id = ?", slug, name, workspaceId);
    }

    void updateWorkspaceType(long workspaceId, WorkspaceType type) {
        jdbc.update("UPDATE workspaces SET type = ? WHERE id = ?", type.name(), workspaceId);
    }

    public void markWorkspaceDeleted(long workspaceId, Instant deletedAt, Instant purgeAfter) {
        jdbc.update("UPDATE workspaces SET deleted_at = ?, purge_after = ? WHERE id = ? AND deleted_at IS NULL",
                Timestamp.from(deletedAt), Timestamp.from(purgeAfter), workspaceId);
    }

    void markWorkspaceRestored(long workspaceId) {
        jdbc.update("UPDATE workspaces SET deleted_at = NULL, purge_after = NULL WHERE id = ? AND deleted_at IS NOT NULL",
                workspaceId);
    }

    public int revokePendingInvitations(long workspaceId, Instant now) {
        return jdbc.update(
                "UPDATE workspace_invitations SET revoked_at = ? "
                        + "WHERE workspace_id = ? AND accepted_at IS NULL AND revoked_at IS NULL",
                Timestamp.from(now), workspaceId);
    }

    /**
     * Disables every enabled source of the workspace across all of its projects in the caller's
     * active transaction. {@code log_sources} has row-level security per project, so this single
     * statement elevates {@code app.system} for the query only (allow-listed in {@code SystemScopeTest}).
     */
    public int disableWorkspaceSources(long workspaceId) {
        return TenantAwareDataSource.queryAsSystemInTransaction(jdbc,
                "soft-deleting a workspace disables all of its sources across all its projects in one transaction",
                "WITH updated AS (UPDATE log_sources SET enabled = false WHERE workspace_id = ? AND enabled = true "
                        + "RETURNING id) SELECT id FROM updated",
                Long.class, workspaceId).size();
    }

    long insertProject(long workspaceId, String slug, String name) {
        return jdbc.queryForObject("INSERT INTO projects (workspace_id, slug, name) VALUES (?, ?, ?) RETURNING id",
                Long.class, workspaceId, slug, name);
    }

    Optional<ProjectRow> findProject(long projectId) {
        return jdbc.query(
                "SELECT p.id, p.workspace_id, p.slug, p.name FROM projects p "
                        + "JOIN workspaces w ON w.id = p.workspace_id AND w.deleted_at IS NULL "
                        + "WHERE p.id = ? AND p.deleted_at IS NULL",
                (rs, row) -> new ProjectRow(rs.getLong("id"), rs.getLong("workspace_id"), rs.getString("slug"),
                        rs.getString("name")), projectId).stream().findFirst();
    }

    void updateProject(long projectId, String slug, String name) {
        jdbc.update("UPDATE projects SET slug = ?, name = ? WHERE id = ?", slug, name, projectId);
    }

    long liveProjects(long workspaceId) {
        return jdbc.queryForObject("SELECT count(*) FROM projects WHERE workspace_id = ? AND deleted_at IS NULL",
                Long.class, workspaceId);
    }

    /** Users who can open the project right now; they are told when it is gone. */
    List<Long> usersWithAccess(long projectId) {
        return jdbc.queryForList("SELECT user_id FROM " + ProjectAccessSql.PROJECT_ACCESS
                + " access WHERE access.project_id = ?", Long.class, projectId);
    }

    void markDeleted(long projectId) {
        jdbc.update("UPDATE projects SET deleted_at = now() WHERE id = ? AND deleted_at IS NULL", projectId);
    }

    /**
     * Switches off everything of the project that works without a user: sources stop collecting and
     * refuse pushes, keys stop authenticating, rules stop firing. Runs in the scope of the project, so
     * the row level security of these tables applies; the project is named as well.
     */
    void deactivateProjectData(long workspaceId, long projectId) {
        jdbc.update("UPDATE log_sources SET enabled = false WHERE workspace_id = ? AND project_id = ?",
                workspaceId, projectId);
        jdbc.update("UPDATE api_keys SET revoked_at = now() WHERE workspace_id = ? AND project_id = ? "
                + "AND revoked_at IS NULL", workspaceId, projectId);
        jdbc.update("UPDATE alarm_rules SET enabled = false WHERE workspace_id = ? AND project_id = ?",
                workspaceId, projectId);
    }

    private boolean exists(String sql, Object... args) {
        return Boolean.TRUE.equals(jdbc.queryForObject(sql, Boolean.class, args));
    }
}
