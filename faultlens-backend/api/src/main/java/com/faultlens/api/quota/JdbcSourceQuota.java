package com.faultlens.api.quota;

import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.SourceQuota;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Locks the workspace row, then counts all its sources, enabled or not, in live projects. The
 * workspace lock makes two creates of the last free source take turns. {@code log_sources} has row
 * level security per project, so {@link QuotaService#sourcesOf} counts in the system scope, and only
 * when the workspace has limits.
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
        long used = quota.sourcesOf(workspaceId);
        QuotaService.require(limits.get().sources(), "sources", used);
    }
}
