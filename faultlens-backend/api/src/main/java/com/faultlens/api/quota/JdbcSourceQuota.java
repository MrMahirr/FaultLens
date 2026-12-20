package com.faultlens.api.quota;

import com.faultlens.api.config.TenantAwareDataSource;
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.SourceQuota;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Locks the workspace row, then counts all its sources, enabled or not, in live projects. The
 * workspace lock makes two creates of the last free source take turns. {@code log_sources} has row
 * level security per project, so the count runs in the system scope, as one query and only when the
 * workspace has limits.
 */
@Component
class JdbcSourceQuota implements SourceQuota {
    private final JdbcTemplate jdbc;
    private final QuotaService quota;

    JdbcSourceQuota(JdbcTemplate jdbc, QuotaService quota) {
        this.jdbc = jdbc;
        this.quota = quota;
    }

    @Override
    public void requireRoom(long workspaceId) {
        boolean live = !jdbc.queryForList(
                "SELECT 1 FROM workspaces WHERE id = ? AND deleted_at IS NULL FOR UPDATE",
                Integer.class, workspaceId).isEmpty();
        if (!live) {
            throw new ResourceNotFoundException("Project not found", "PROJECT_NOT_FOUND");
        }
        Optional<WorkspaceLimits> limits = quota.limitsOf(workspaceId);
        if (limits.isEmpty()) {
            return;
        }
        long used = TenantAwareDataSource.queryAsSystemInTransaction(jdbc,
                "the sources of a workspace are counted over all its projects against its limit",
                """
                SELECT count(*) FROM log_sources ls
                  JOIN projects p ON p.id = ls.project_id AND p.deleted_at IS NULL
                 WHERE ls.workspace_id = ?
                """, Long.class, workspaceId).get(0);
        QuotaService.require(limits.get().sources(), "sources", used);
    }
}
