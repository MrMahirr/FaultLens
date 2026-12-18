package com.faultlens.api.workspace;

import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Reads and writes the rows of workspaces and projects themselves (P11 / 11). Plain SQL with named
 * columns: the application's role may write exactly these columns (V34), and an entity update would
 * write all of them.
 */
@Repository
@RequiredArgsConstructor
class WorkspaceCatalog {
    /** A live workspace, as far as management needs it. */
    record WorkspaceRow(String slug, String name, WorkspaceType type) {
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

    /** Locks the workspace row until the end of the transaction: managers of one workspace take turns. */
    Optional<WorkspaceRow> lockWorkspace(long workspaceId) {
        return jdbc.query("SELECT slug, name, type FROM workspaces WHERE id = ? AND deleted_at IS NULL FOR UPDATE",
                (rs, row) -> new WorkspaceRow(rs.getString("slug"), rs.getString("name"),
                        WorkspaceType.valueOf(rs.getString("type"))), workspaceId)
                .stream().findFirst();
    }

    void updateWorkspace(long workspaceId, String slug, String name) {
        jdbc.update("UPDATE workspaces SET slug = ?, name = ? WHERE id = ?", slug, name, workspaceId);
    }

    void updateWorkspaceType(long workspaceId, WorkspaceType type) {
        jdbc.update("UPDATE workspaces SET type = ? WHERE id = ?", type.name(), workspaceId);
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
