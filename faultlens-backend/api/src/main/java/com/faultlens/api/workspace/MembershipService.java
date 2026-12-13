package com.faultlens.api.workspace;

import static com.faultlens.api.workspace.ProjectAccessSql.PROJECT_ACCESS;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

/**
 * Answers who may use which project (P11 / A3).
 *
 * <p>Deliberately not cached: a removed member must lose access with their next request.
 */
@Service
@RequiredArgsConstructor
public class MembershipService {
    private static final String ACCESS = """
            SELECT access.user_id, access.workspace_id, access.project_id, access.role
              FROM unnest(?::bigint[], ?::bigint[]) AS wanted (user_id, project_id)
              JOIN %s access ON access.user_id = wanted.user_id AND access.project_id = wanted.project_id
            """.formatted(PROJECT_ACCESS);
    private static final String USERS = """
            SELECT u.id, u.username
              FROM %s access JOIN users u ON u.id = access.user_id
             WHERE access.project_id = ?
            """.formatted(PROJECT_ACCESS);
    private static final RowMapper<ProjectUser> USER = (rs, row) ->
            new ProjectUser(rs.getLong("id"), rs.getString("username"));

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

    /** Everyone with access to the project, by name. */
    public List<ProjectUser> users(long projectId) {
        return jdbc.query(USERS + " ORDER BY u.username", USER, projectId);
    }

    /** The user with this name, if they have access to the project. */
    public Optional<ProjectUser> user(long projectId, String username) {
        return jdbc.query(USERS + " AND u.username = ?", USER, projectId, username).stream().findFirst();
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
