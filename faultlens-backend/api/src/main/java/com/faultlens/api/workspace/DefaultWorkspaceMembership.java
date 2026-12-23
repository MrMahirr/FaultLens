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
 * Keeps the seeded default workspace aligned with the legacy global user role: platform user
 * administration ({@code /api/v1/platform/users}) still sets a role, and this bridge turns it into the
 * account's membership of the default workspace. Its owners and admins also manage its members
 * through the workspace member endpoints (P11 / 18, {@link WorkspaceMemberService}); the next platform
 * role change of an account overwrites its default-workspace role again.
 *
 * <p><strong>Lock order of account changes</strong> (P11 / 17): the default workspace's row first
 * ({@link #lockDefaultWorkspace}), then the account's {@code users} row, then any other workspace
 * rows in id order. User administration ({@code UserService}), account deletion
 * ({@code AccountDeletionService}) and the staff password reset and the ownership transfer of
 * {@link WorkspaceMemberService} (the new owner stops being managed) follow it, so they wait for each
 * other instead of deadlocking. Membership changes that touch no account (role changes, ending an
 * invited membership, making a staff account) take only the workspace's row: they hold no other lock
 * while waiting for it, so they cannot close a cycle. Accepting an invitation (P11 / 19,
 * {@link InvitationAcceptanceService}) locks the account's row and then the workspace; this row comes
 * before them when the default workspace is the one joined.
 *
 * <p>The bridge works only on accounts that are not managed by another workspace: a staff account of a
 * company belongs to that company alone, so {@code UserService} refuses a platform role change of one
 * ({@code 409 ACCOUNT_MANAGED}) before {@link #updateRole} would add it to the default workspace. Nor
 * does it take hold of an account that is somebody's own in another workspace, see
 * {@link #syncAccountManagement}.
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
     * administrators and owners of any workspace (live or soft-deleted within its restore window)
     * have {@code managed_by_workspace_id = NULL}; all other accounts are managed by the default
     * workspace (preserving an existing workspace if already set). Must run after membership updates
     * so ownership transfers are reflected.
     *
     * <p>An unmanaged account stays unmanaged when it is a member of another workspace (live or
     * soft-deleted) or ever accepted an invitation (P11 / 19, V50): the managers of the default
     * workspace could otherwise reset its password and act in (or restore) that workspace.
     * {@code users.joined_by_invitation} keeps this durable even after the inviting workspace and
     * its {@code workspace_invitations} rows are purged. The caller holds the account's row lock,
     * which accepting an invitation takes as well: either the acceptance is committed and seen here,
     * or it comes second and finds the account managed.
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
                                 JOIN workspaces w ON w.id = wm.workspace_id
                                WHERE wm.user_id = users.id
                                  AND wm.role = ?
                           ) THEN NULL
                           WHEN managed_by_workspace_id IS NULL AND (
                               EXISTS (
                                   SELECT 1
                                     FROM workspace_members wm
                                     JOIN workspaces w ON w.id = wm.workspace_id
                                    WHERE wm.user_id = users.id
                                      AND wm.workspace_id <> ?
                               )
                               OR joined_by_invitation
                               OR EXISTS (SELECT 1 FROM workspace_invitations i WHERE i.accepted_by = users.id)
                           ) THEN NULL
                           ELSE COALESCE(managed_by_workspace_id, ?)
                       END
                 WHERE id = ?
                """, admin, admin, WorkspaceRole.OWNER.name(), DEFAULT_WORKSPACE_ID, DEFAULT_WORKSPACE_ID, userId);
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
