package com.faultlens.api.workspace;

import com.faultlens.api.security.Roles;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps the seeded default workspace aligned with the legacy global user role.
 * This bridge remains until workspace member management is implemented in Task 18.
 *
 * <p><strong>Lock order of account changes</strong> (P11 / 17): the default workspace's row first
 * ({@link #lockDefaultWorkspace}), then the account's {@code users} row, then any other workspace
 * rows in id order. User administration ({@code UserService}) and self-service account deletion
 * ({@code AccountDeletionService}) both follow it, so they wait for each other instead of
 * deadlocking.
 */
@Service
@RequiredArgsConstructor
public class DefaultWorkspaceMembership {
    public static final long DEFAULT_WORKSPACE_ID = 1L;
    public static final long DEFAULT_PROJECT_ID = 1L;

    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;

    @Transactional
    public void addNewUser(long userId, String role) {
        lockDefaultWorkspace();
        applyRole(userId, role, null);
    }

    @Transactional
    public void updateRole(long userId, String role, long actingAdminId) {
        lockDefaultWorkspace();
        applyRole(userId, role, actingAdminId);
        events.publishEvent(new MembershipChangedEvent(userId));
    }

    /** Serializes user administration and rejects actors whose global role changed while waiting. */
    @Transactional
    public void lockAndVerifyActingAdmin(long actingAdminId) {
        lockDefaultWorkspace();
        String role = jdbc.queryForObject(
                "SELECT COALESCE((SELECT role FROM users WHERE id = ? AND deleted_at IS NULL), '')",
                String.class, actingAdminId);
        if (!Roles.ADMIN.equals(role)) {
            throw new AccessDeniedException("The acting user is no longer an admin");
        }
    }

    /**
     * Re-checks in the database that the caller is still a platform administrator, instead of
     * trusting the role in a token that may be up to its lifetime old, and holds a share lock on
     * their row until the transaction ends: a demotion or deletion of the caller waits for it, so
     * the check cannot go stale before the write commits. Must run inside the caller's transaction.
     */
    public void requireActingAdmin(long actingAdminId) {
        String role = jdbc.query("SELECT role FROM users WHERE id = ? FOR SHARE",
                rs -> rs.next() ? rs.getString(1) : "", actingAdminId);
        if (!Roles.ADMIN.equals(role)) {
            throw new AccessDeniedException("The acting user is no longer an admin");
        }
    }

    private void applyRole(long userId, String role, Long actingAdminId) {
        boolean admin = Roles.ADMIN.equals(role);
        if (admin) {
            Boolean hasOwner = jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM workspace_members WHERE workspace_id = ? AND role = ?)",
                    Boolean.class, DEFAULT_WORKSPACE_ID, WorkspaceRole.OWNER.name());
            WorkspaceRole membershipRole = Boolean.TRUE.equals(hasOwner) ? WorkspaceRole.ADMIN : WorkspaceRole.OWNER;
            jdbc.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, ?) "
                    + "ON CONFLICT (workspace_id, user_id) DO UPDATE SET role = "
                    + "CASE WHEN workspace_members.role = ? THEN ? ELSE EXCLUDED.role END",
                    DEFAULT_WORKSPACE_ID, userId, membershipRole.name(), WorkspaceRole.OWNER.name(),
                    WorkspaceRole.OWNER.name());
            jdbc.update("DELETE FROM project_members WHERE project_id = ? AND user_id = ?", DEFAULT_PROJECT_ID, userId);
        } else {
            if (actingAdminId != null) {
                transferOwnershipIfNeeded(userId, actingAdminId);
            }
            jdbc.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, ?) "
                    + "ON CONFLICT (workspace_id, user_id) DO UPDATE SET role = ?",
                    DEFAULT_WORKSPACE_ID, userId, WorkspaceRole.MEMBER.name(), WorkspaceRole.MEMBER.name());
            ProjectRole projectRole = ProjectRole.valueOf(role);
            jdbc.update("INSERT INTO project_members (project_id, user_id, role) VALUES (?, ?, ?) "
                    + "ON CONFLICT (project_id, user_id) DO UPDATE SET role = EXCLUDED.role",
                    DEFAULT_PROJECT_ID, userId, projectRole.name());
        }
        syncAccountManagement(userId, admin);
    }

    /**
     * Single source of truth mirroring V35's {@code managed_by_workspace_id} rule: platform
     * administrators and owners of any live workspace have {@code managed_by_workspace_id = NULL};
     * all other accounts are managed by the default workspace (preserving an existing workspace if
     * already set). Must run after membership updates so ownership transfers are reflected.
     */
    private void syncAccountManagement(long userId, boolean admin) {
        jdbc.update("""
                UPDATE users
                   SET platform_admin = ?,
                       managed_by_workspace_id = CASE
                           WHEN ? THEN NULL
                           WHEN EXISTS (
                               SELECT 1
                                 FROM workspace_members wm
                                 JOIN workspaces w ON w.id = wm.workspace_id AND w.deleted_at IS NULL
                                WHERE wm.user_id = users.id
                                  AND wm.role = ?
                           ) THEN NULL
                           ELSE COALESCE(managed_by_workspace_id, ?)
                       END
                 WHERE id = ?
                """, admin, admin, WorkspaceRole.OWNER.name(), DEFAULT_WORKSPACE_ID, userId);
    }

    /**
     * The first lock of every transaction that changes accounts (see the class comment). Fails
     * loudly if the default workspace is missing or soft-deleted: memberships would otherwise be
     * written into a workspace nobody can reach.
     */
    public void lockDefaultWorkspace() {
        List<Long> live = jdbc.queryForList("SELECT id FROM workspaces WHERE id = ? AND deleted_at IS NULL FOR UPDATE",
                Long.class, DEFAULT_WORKSPACE_ID);
        if (live.isEmpty()) {
            throw new IllegalStateException("The default workspace (id " + DEFAULT_WORKSPACE_ID
                    + ") is missing or deleted; accounts cannot be administered");
        }
    }

    /**
     * Hands default-workspace ownership to {@code actingAdminId} when {@code userId} currently
     * holds it, announcing the change for the new owner (the caller announces {@code userId}'s own
     * change). Caller must already hold the default workspace lock inside an active transaction.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void transferOwnershipIfNeeded(long userId, long actingAdminId) {
        int affected = jdbc.update("UPDATE workspace_members SET role = ? "
                + "WHERE workspace_id = ? AND user_id = ? AND role = ?",
                WorkspaceRole.ADMIN.name(), DEFAULT_WORKSPACE_ID, userId, WorkspaceRole.OWNER.name());
        if (affected > 0) {
            jdbc.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, ?) "
                    + "ON CONFLICT (workspace_id, user_id) DO UPDATE SET role = ?",
                    DEFAULT_WORKSPACE_ID, actingAdminId, WorkspaceRole.OWNER.name(), WorkspaceRole.OWNER.name());
            // The acting admin just became the owner: their open sessions must re-read their access.
            events.publishEvent(new MembershipChangedEvent(actingAdminId));
        }
    }
}
