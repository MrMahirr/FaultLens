package com.faultlens.api.workspace;

import com.faultlens.api.dto.WorkspaceMemberDtos.ProjectRoleAssignment;
import com.faultlens.api.dto.WorkspaceMemberDtos.WorkspaceMemberResponse;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The membership rows of one workspace (P11 / 18): who is in it with which role, and their roles in
 * its projects. Every statement names the workspace, so a member of another workspace is never read
 * or changed through it.
 *
 * <p>Writers of a workspace's memberships hold that workspace's row lock
 * ({@link WorkspaceCatalog#lockWorkspace}); reads made under the same lock stay true until commit.
 */
@Repository
@RequiredArgsConstructor
class WorkspaceMembers {
    /** A live member of the workspace, as the management rules need it. */
    record Membership(long userId, WorkspaceRole role, Long managedByWorkspaceId) {
        boolean managedBy(long workspaceId) {
            return managedByWorkspaceId != null && managedByWorkspaceId == workspaceId;
        }
    }

    private static final String MEMBERS = """
            SELECT u.id, u.username, u.email, u.pending_email, wm.role, wm.joined_at, u.must_change_password,
                   u.managed_by_workspace_id IS NOT NULL AND u.managed_by_workspace_id = wm.workspace_id AS managed
              FROM workspace_members wm
              JOIN users u ON u.id = wm.user_id AND u.deleted_at IS NULL
             WHERE wm.workspace_id = ?
            """;
    private static final String PROJECT_ROLES = """
            SELECT pm.user_id, pm.project_id, pm.role
              FROM project_members pm
              JOIN projects p ON p.id = pm.project_id AND p.deleted_at IS NULL
             WHERE p.workspace_id = ?
            """;

    private final JdbcTemplate jdbc;

    /** Every live member of the workspace by name, with their live projects of this workspace. */
    List<WorkspaceMemberResponse> list(long workspaceId) {
        return read(workspaceId, MEMBERS + " ORDER BY lower(u.username), u.id", PROJECT_ROLES, workspaceId);
    }

    /** One member as {@link #list} shows it; empty if the user is no live member of the workspace. */
    Optional<WorkspaceMemberResponse> find(long workspaceId, long userId) {
        return read(workspaceId, MEMBERS + " AND u.id = ?", PROJECT_ROLES + " AND pm.user_id = ?", workspaceId, userId)
                .stream().findFirst();
    }

    /** The live member's role and who manages the account; empty for everybody else. */
    Optional<Membership> membership(long workspaceId, long userId) {
        return jdbc.query("""
                SELECT wm.user_id, wm.role, u.managed_by_workspace_id
                  FROM workspace_members wm
                  JOIN users u ON u.id = wm.user_id AND u.deleted_at IS NULL
                 WHERE wm.workspace_id = ? AND wm.user_id = ?
                """, (rs, row) -> new Membership(rs.getLong("user_id"), WorkspaceRole.valueOf(rs.getString("role")),
                        (Long) rs.getObject("managed_by_workspace_id", Long.class)), workspaceId, userId)
                .stream().findFirst();
    }

    /** The workspace that manages the account, if any; read without a lock to choose the removal path. */
    Optional<Long> managingWorkspace(long userId) {
        return jdbc.query("SELECT managed_by_workspace_id FROM users WHERE id = ? AND deleted_at IS NULL",
                (rs, row) -> rs.getObject(1, Long.class), userId).stream().filter(java.util.Objects::nonNull).findFirst();
    }

    boolean hasOtherOwner(long workspaceId, long userId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM workspace_members "
                + "WHERE workspace_id = ? AND role = 'OWNER' AND user_id <> ?)", Boolean.class, workspaceId, userId));
    }

    /** Whether a live member of the workspace has this (canonical) address, verified or not. */
    boolean hasMemberWithEmail(long workspaceId, String email) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM workspace_members wm "
                + "JOIN users u ON u.id = wm.user_id AND u.deleted_at IS NULL "
                + "WHERE wm.workspace_id = ? AND u.email IS NOT NULL AND lower(u.email) = lower(?))",
                Boolean.class, workspaceId, email));
    }

    /** Those of the ids that are live projects of the workspace. */
    Set<Long> liveProjects(long workspaceId, Collection<Long> projectIds) {
        if (projectIds.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(jdbc.queryForList("SELECT id FROM projects WHERE workspace_id = ? AND deleted_at IS NULL "
                + "AND id = ANY (?)", Long.class, workspaceId, projectIds.toArray(Long[]::new)));
    }

    void insert(long workspaceId, long userId, WorkspaceRole role) {
        jdbc.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, ?)",
                workspaceId, userId, role.name());
    }

    void setRole(long workspaceId, long userId, WorkspaceRole role) {
        jdbc.update("UPDATE workspace_members SET role = ? WHERE workspace_id = ? AND user_id = ?",
                role.name(), workspaceId, userId);
    }

    /**
     * Replaces the member's roles in the projects of this workspace (and only of this one) by the given
     * ones, which must name live projects of the workspace.
     */
    void replaceProjectRoles(long workspaceId, long userId, List<ProjectRoleAssignment> roles) {
        deleteProjectRoles(workspaceId, userId);
        for (ProjectRoleAssignment assignment : roles) {
            jdbc.update("INSERT INTO project_members (project_id, user_id, role) VALUES (?, ?, ?)",
                    assignment.projectId(), userId, ProjectRole.valueOf(assignment.role()).name());
        }
    }

    /** Ends the membership: the workspace row and the roles in the workspace's projects (deleted ones too). */
    void remove(long workspaceId, long userId) {
        deleteProjectRoles(workspaceId, userId);
        jdbc.update("DELETE FROM workspace_members WHERE workspace_id = ? AND user_id = ?", workspaceId, userId);
    }

    private void deleteProjectRoles(long workspaceId, long userId) {
        jdbc.update("DELETE FROM project_members pm USING projects p WHERE p.id = pm.project_id "
                + "AND p.workspace_id = ? AND pm.user_id = ?", workspaceId, userId);
    }

    private List<WorkspaceMemberResponse> read(long workspaceId, String members, String projectRoles, Object... args) {
        Map<Long, List<ProjectRoleAssignment>> rolesByUser = new HashMap<>();
        jdbc.query(projectRoles + " ORDER BY pm.project_id", rs -> {
            rolesByUser.computeIfAbsent(rs.getLong("user_id"), ignored -> new ArrayList<>())
                    .add(new ProjectRoleAssignment(rs.getLong("project_id"), rs.getString("role")));
        }, args);
        return jdbc.query(members, (rs, row) -> {
            long userId = rs.getLong("id");
            boolean managed = rs.getBoolean("managed");
            Timestamp joined = rs.getTimestamp("joined_at");
            return new WorkspaceMemberResponse(userId, rs.getString("username"), rs.getString("email"),
                    managed ? rs.getString("pending_email") : null,
                    WorkspaceRole.valueOf(rs.getString("role")), managed,
                    managed && rs.getBoolean("must_change_password"),
                    joined == null ? null : joined.toInstant(),
                    List.copyOf(rolesByUser.getOrDefault(userId, List.of())));
        }, args);
    }
}
