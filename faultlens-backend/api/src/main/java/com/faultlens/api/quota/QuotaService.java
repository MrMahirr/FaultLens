package com.faultlens.api.quota;

import com.faultlens.api.config.TenantAwareDataSource;
import com.faultlens.api.workspace.SuperOwners;
import com.faultlens.common.exception.ConflictException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

    /** The workspace's daily line limit, for each live workspace that has one; a super owner's workspace is missing. */
    public Map<Long, Long> dailyLineLimits() {
        Map<Long, Long> limits = new LinkedHashMap<>();
        jdbc.query("""
                SELECT w.id, CASE WHEN w.type = 'PERSONAL' THEN s.quota_personal_daily_lines
                                  ELSE s.quota_company_daily_lines END AS daily_lines
                  FROM workspaces w, (SELECT * FROM system_settings ORDER BY id LIMIT 1) s
                 WHERE w.deleted_at IS NULL
                   AND NOT EXISTS (SELECT 1
                                     FROM workspace_members wm
                                     JOIN platform_owners po ON po.user_id = wm.user_id
                                     JOIN users u ON u.id = wm.user_id AND u.deleted_at IS NULL
                                    WHERE wm.workspace_id = w.id AND wm.role = 'OWNER')
                """, rs -> {
                    limits.put(rs.getLong("id"), rs.getLong("daily_lines"));
                });
        return limits;
    }

    /** Live projects (not deleted) count. */
    public void requireRoomForProject(long workspaceId) {
        limitsOf(workspaceId).ifPresent(limits -> require(limits.projects(), "projects", projectsOf(workspaceId)));
    }

    /** Members plus the open invitations that have not expired: an invitation has reserved its place. */
    public void requireRoomForInvitation(long workspaceId) {
        limitsOf(workspaceId).ifPresent(limits -> require(limits.members(), "members", membersAndInvitationsOf(workspaceId)));
    }

    /** Members only: the invitation being accepted is already counted among the invitations. */
    public void requireRoomForMember(long workspaceId) {
        limitsOf(workspaceId).ifPresent(limits -> require(limits.members(), "members", membersOf(workspaceId)));
    }

    public long projectsOf(long workspaceId) {
        return count("SELECT count(*) FROM projects WHERE workspace_id = ? AND deleted_at IS NULL", workspaceId);
    }

    public long membersOf(long workspaceId) {
        return count("SELECT count(*) FROM workspace_members WHERE workspace_id = ?", workspaceId);
    }

    /** The number the limit of the members is held against when somebody is invited. */
    public long membersAndInvitationsOf(long workspaceId) {
        return count("""
                SELECT (SELECT count(*) FROM workspace_members WHERE workspace_id = ?)
                     + (SELECT count(*) FROM workspace_invitations
                         WHERE workspace_id = ? AND accepted_at IS NULL AND revoked_at IS NULL
                           AND expires_at > now())
                """, workspaceId, workspaceId);
    }

    /**
     * All sources of the workspace, enabled or not, in live projects. {@code log_sources} has row level
     * security per project, so the count runs in the system scope, as one query. It joins the caller's
     * transaction (the writer's, under its workspace lock) or makes its own (the usage endpoint).
     */
    @Transactional
    public long sourcesOf(long workspaceId) {
        return TenantAwareDataSource.queryAsSystemInTransaction(jdbc,
                "the sources of a workspace are counted over all its projects against its limit",
                """
                SELECT count(*) FROM log_sources ls
                  JOIN projects p ON p.id = ls.project_id AND p.deleted_at IS NULL
                 WHERE ls.workspace_id = ?
                """, Long.class, workspaceId).get(0);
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
