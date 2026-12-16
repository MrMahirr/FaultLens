package com.faultlens.api.workspace;

import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.ProjectLiveness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Checks the project row with a share lock (V34 grants {@code UPDATE (name, slug, deleted_at)}, which
 * PostgreSQL requires for {@code FOR SHARE}). {@code ProjectService.delete} updates this row, so it
 * and a writer that got here first never overlap: whichever comes second waits and then sees the
 * other's result.
 */
@Component
class JdbcProjectLiveness implements ProjectLiveness {
    private final JdbcTemplate jdbc;

    JdbcProjectLiveness(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void requireLive(long projectId) {
        boolean live = !jdbc.queryForList(
                "SELECT 1 FROM projects p JOIN workspaces w ON w.id = p.workspace_id "
                        + "WHERE p.id = ? AND p.deleted_at IS NULL AND w.deleted_at IS NULL FOR SHARE",
                Integer.class, projectId).isEmpty();
        if (!live) {
            throw new ResourceNotFoundException("Project not found", "PROJECT_NOT_FOUND");
        }
    }
}
