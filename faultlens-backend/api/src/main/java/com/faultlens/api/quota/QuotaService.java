package com.faultlens.api.quota;

import com.faultlens.api.workspace.SuperOwners;
import com.faultlens.common.exception.ConflictException;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * What a workspace may hold (P11 / 22): its projects, its members and invitations, and (through
 * {@link JdbcSourceQuota}) its sources. The limits are those of the workspace's type in
 * {@code system_settings}, read from the database on each call, so a changed limit counts at once on
 * every instance; a workspace a super owner owns ({@link SuperOwners#ownsWorkspace}) has none.
 *
 * <p>The caller holds the workspace's row lock ({@code WorkspaceCatalog.lockWorkspace}) and asks
 * before it writes, so the counts of parallel requests cannot interleave (asking without the lock as
 * well, to refuse early, is fine as long as the answer under the lock decides). A workspace that is over a
 * lowered limit keeps everything it has; it only cannot add.
 */
@Service
@RequiredArgsConstructor
public class QuotaService {
    static final String CODE = "QUOTA_EXCEEDED";

    private final JdbcTemplate jdbc;
    private final SuperOwners superOwners;

    /** Empty means unlimited (a super owner's workspace). */
    public Optional<WorkspaceLimits> limitsOf(long workspaceId) {
        if (superOwners.ownsWorkspace(workspaceId)) {
            return Optional.empty();
        }
        return jdbc.query("""
                SELECT w.type, s.quota_personal_daily_lines, s.quota_personal_projects,
                       s.quota_personal_members, s.quota_personal_sources, s.quota_company_daily_lines,
                       s.quota_company_projects, s.quota_company_members, s.quota_company_sources
                  FROM workspaces w, (SELECT * FROM system_settings ORDER BY id LIMIT 1) s
                 WHERE w.id = ?
                """, (rs, row) -> "PERSONAL".equals(rs.getString("type"))
                        ? new WorkspaceLimits(rs.getLong("quota_personal_daily_lines"),
                                rs.getInt("quota_personal_projects"), rs.getInt("quota_personal_members"),
                                rs.getInt("quota_personal_sources"))
                        : new WorkspaceLimits(rs.getLong("quota_company_daily_lines"),
                                rs.getInt("quota_company_projects"), rs.getInt("quota_company_members"),
                                rs.getInt("quota_company_sources")), workspaceId).stream().findFirst();
    }

    /** Live projects (not deleted) count. */
    public void requireRoomForProject(long workspaceId) {
        limitsOf(workspaceId).ifPresent(limits -> require(limits.projects(), "projects", count(
                "SELECT count(*) FROM projects WHERE workspace_id = ? AND deleted_at IS NULL", workspaceId)));
    }

    /** Members plus the open invitations that have not expired: an invitation has reserved its place. */
    public void requireRoomForInvitation(long workspaceId) {
        limitsOf(workspaceId).ifPresent(limits -> require(limits.members(), "members", count("""
                SELECT (SELECT count(*) FROM workspace_members WHERE workspace_id = ?)
                     + (SELECT count(*) FROM workspace_invitations
                         WHERE workspace_id = ? AND accepted_at IS NULL AND revoked_at IS NULL
                           AND expires_at > now())
                """, workspaceId, workspaceId)));
    }

    /** Members only: the invitation being accepted is already counted among the invitations. */
    public void requireRoomForMember(long workspaceId) {
        limitsOf(workspaceId).ifPresent(limits -> require(limits.members(), "members", count(
                "SELECT count(*) FROM workspace_members WHERE workspace_id = ?", workspaceId)));
    }

    static void require(int limit, String kind, long used) {
        if (used >= limit) {
            throw new ConflictException("This workspace has reached its limit of " + limit + " " + kind, CODE);
        }
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }
}
