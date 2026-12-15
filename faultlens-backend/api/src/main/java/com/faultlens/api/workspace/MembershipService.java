package com.faultlens.api.workspace;

import static com.faultlens.api.workspace.ProjectAccessSql.PROJECT_ACCESS;

import com.faultlens.api.dto.WorkspaceDtos.WorkspaceProjectResponse;
import com.faultlens.api.dto.WorkspaceDtos.WorkspaceResponse;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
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
    private static final String USER_WORKSPACES = """
            SELECT w.id, w.slug, w.name, w.type, wm.role
              FROM workspace_members wm
              JOIN workspaces w ON w.id = wm.workspace_id AND w.deleted_at IS NULL
             WHERE wm.user_id = ?
             ORDER BY w.id
            """;
    private static final String USER_PROJECTS = """
            SELECT p.id, p.workspace_id, p.slug, p.name, access.role
              FROM projects p
              JOIN %s access ON access.project_id = p.id
             WHERE access.user_id = ?
             ORDER BY p.workspace_id, p.id
            """.formatted(PROJECT_ACCESS);
    private static final String WORKSPACE_ROLE = """
            SELECT wm.role
              FROM workspace_members wm
              JOIN workspaces w ON w.id = wm.workspace_id AND w.deleted_at IS NULL
             WHERE wm.workspace_id = ? AND wm.user_id = ?
            """;
    private static final String SOLE_OWNED = """
            SELECT w.name
              FROM workspace_members me
              JOIN workspaces w ON w.id = me.workspace_id AND w.deleted_at IS NULL
             WHERE me.user_id = ? AND me.role = 'OWNER' AND w.id <> ?
               AND NOT EXISTS (SELECT 1 FROM workspace_members other
                                WHERE other.workspace_id = w.id AND other.role = 'OWNER' AND other.user_id <> me.user_id)
             ORDER BY w.name
            """;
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

    /**
     * Workspaces the user belongs to and the projects they may open in each (P11 / 10).
     * Workspace OWNER/ADMIN see every project with effective role {@code ADMIN}; workspace MEMBER
     * sees only their assigned projects with their project role. Deleted workspaces are excluded.
     */
    public List<WorkspaceResponse> workspacesOf(long userId) {
        Map<Long, List<WorkspaceProjectResponse>> projectsByWorkspace = new LinkedHashMap<>();
        jdbc.query(USER_PROJECTS, rs -> {
            long workspaceId = rs.getLong("workspace_id");
            projectsByWorkspace.computeIfAbsent(workspaceId, ignored -> new ArrayList<>())
                    .add(new WorkspaceProjectResponse(
                            rs.getLong("id"),
                            rs.getString("slug"),
                            rs.getString("name"),
                            rs.getString("role")));
        }, userId);

        return jdbc.query(USER_WORKSPACES, (rs, row) -> {
            long workspaceId = rs.getLong("id");
            return new WorkspaceResponse(
                    workspaceId,
                    rs.getString("slug"),
                    rs.getString("name"),
                    WorkspaceType.valueOf(rs.getString("type")),
                    WorkspaceRole.valueOf(rs.getString("role")),
                    List.copyOf(projectsByWorkspace.getOrDefault(workspaceId, List.of())));
        }, userId);
    }

    /**
     * Names of the workspaces whose only owner is this user (the default workspace aside: its
     * ownership passes to the acting admin when its owner goes). Such a workspace would be left with
     * nobody who can manage it or delete it.
     */
    public List<String> soleOwnedWorkspaces(long userId) {
        return jdbc.queryForList(SOLE_OWNED, String.class, userId, DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID);
    }

    /** The user's role in the workspace; empty for strangers and for workspaces that do not exist. */
    public Optional<WorkspaceRole> workspaceRole(long userId, long workspaceId) {
        return jdbc.query(WORKSPACE_ROLE, (rs, row) -> WorkspaceRole.valueOf(rs.getString("role")),
                workspaceId, userId).stream().findFirst();
    }

    /** One of the user's workspaces as {@link #workspacesOf} lists it; empty if they are not a member. */
    public Optional<WorkspaceResponse> workspaceOf(long userId, long workspaceId) {
        return workspacesOf(userId).stream().filter(workspace -> workspace.id() == workspaceId).findFirst();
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
