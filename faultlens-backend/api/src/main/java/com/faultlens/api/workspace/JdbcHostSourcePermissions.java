package com.faultlens.api.workspace;

import com.faultlens.common.tenant.HostSourcePermissions;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Reads the permission from {@code workspaces}. The table has no row level security (V32), so the
 * answer is the same inside a request and on the collector's threads, which have no scope. Not
 * cached: a permission that is taken away counts from the next check.
 */
@Component
class JdbcHostSourcePermissions implements HostSourcePermissions {
    private static final String PERMITTED = "SELECT id FROM workspaces WHERE allow_host_sources AND deleted_at IS NULL";

    private final JdbcTemplate jdbc;

    JdbcHostSourcePermissions(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean allowed(Long workspaceId) {
        return workspaceId != null
                && !jdbc.queryForList(PERMITTED + " AND id = ?", Long.class, workspaceId).isEmpty();
    }

    @Override
    public Set<Long> permittedWorkspaceIds() {
        return Set.copyOf(jdbc.queryForList(PERMITTED, Long.class));
    }
}
