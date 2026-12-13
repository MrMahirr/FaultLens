package com.faultlens.api.workspace;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Answers who may use which project (P11 / A3).
 *
 * <p>Deliberately not cached: a removed member must lose access with their next request.
 */
@Service
@RequiredArgsConstructor
public class MembershipService {
    /**
     * Workspace owners and admins are ADMIN in every project of the workspace; members have the role
     * of their project membership. The workspace membership is always required, so a project
     * membership left behind by a removal grants nothing. Deleted workspaces have no users.
     */
    private static final String ACCESS = """
            SELECT wanted.user_id, p.workspace_id, p.id AS project_id,
                   CASE WHEN wm.role IN ('OWNER', 'ADMIN') THEN 'ADMIN' ELSE pm.role END AS role
              FROM unnest(?::bigint[], ?::bigint[]) AS wanted (user_id, project_id)
              JOIN projects p ON p.id = wanted.project_id
              JOIN workspaces w ON w.id = p.workspace_id AND w.deleted_at IS NULL
              JOIN workspace_members wm ON wm.workspace_id = p.workspace_id AND wm.user_id = wanted.user_id
              LEFT JOIN project_members pm ON pm.project_id = p.id AND pm.user_id = wanted.user_id
             WHERE wm.role IN ('OWNER', 'ADMIN') OR pm.role IS NOT NULL
            """;

    private final JdbcTemplate jdbc;

    /** The user's access to the project; empty for strangers and for projects that do not exist. */
    public Optional<ProjectAccess> access(long userId, long projectId) {
        UserProject wanted = new UserProject(userId, projectId);
        return Optional.ofNullable(load(List.of(wanted)).get(wanted));
    }

    /** Those of the given pairs that have access, checked with one query. */
    public Set<UserProject> withAccess(Collection<UserProject> wanted) {
        return wanted.isEmpty() ? Set.of() : load(wanted).keySet();
    }

    private Map<UserProject, ProjectAccess> load(Collection<UserProject> wanted) {
        Long[] users = wanted.stream().map(UserProject::userId).toArray(Long[]::new);
        Long[] projects = wanted.stream().map(UserProject::projectId).toArray(Long[]::new);
        return jdbc.query(ACCESS, (rs, row) -> Map.entry(
                        new UserProject(rs.getLong("user_id"), rs.getLong("project_id")),
                        new ProjectAccess(rs.getLong("workspace_id"), rs.getLong("project_id"), rs.getString("role"))),
                        users, projects).stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (first, same) -> first));
    }
}
