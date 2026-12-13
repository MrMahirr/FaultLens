package com.faultlens.api.it;

import com.faultlens.api.security.JwtService;
import com.faultlens.common.tenant.TenantScope;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Workspaces, projects and users for the isolation tests, written straight to the tables: there is
 * no API for them yet. Every test gets its own and removes its users again, as other ITs count them.
 */
final class TenantFixture {
    /** A signed-in user. The global role of the token is separate from the memberships on purpose. */
    record User(long id, String username, String token) {
    }

    private final JdbcTemplate jdbc;
    private final JwtService jwt;
    private final List<Long> users = new ArrayList<>();

    TenantFixture(JdbcTemplate jdbc, JwtService jwt) {
        this.jdbc = jdbc;
        this.jwt = jwt;
    }

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 13);
    }

    long workspace() {
        String slug = unique("ws");
        return jdbc.queryForObject("INSERT INTO workspaces (slug, name, type) VALUES (?, ?, 'COMPANY') RETURNING id",
                Long.class, slug, slug);
    }

    TenantScope project(long workspaceId) {
        String slug = unique("p");
        long id = jdbc.queryForObject("INSERT INTO projects (workspace_id, slug, name) VALUES (?, ?, ?) RETURNING id",
                Long.class, workspaceId, slug, slug);
        return new TenantScope(workspaceId, id, false);
    }

    User user(String tokenRole) {
        String username = unique("tenant");
        long id = jdbc.queryForObject("INSERT INTO users (username, password, role) VALUES (?, 'unused', 'VIEWER') "
                + "RETURNING id", Long.class, username);
        users.add(id);
        return new User(id, username, jwt.generateToken(id, username, List.of(tokenRole)));
    }

    User workspaceMember(long workspaceId, String workspaceRole) {
        User user = user("VIEWER");
        joinWorkspace(user, workspaceId, workspaceRole);
        return user;
    }

    User projectMember(TenantScope project, String projectRole) {
        User user = user("VIEWER");
        joinProject(user, project, projectRole);
        return user;
    }

    void joinWorkspace(User user, long workspaceId, String role) {
        jdbc.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, ?)",
                workspaceId, user.id(), role);
    }

    void joinProject(User user, TenantScope project, String role) {
        jdbc.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, 'MEMBER') "
                + "ON CONFLICT DO NOTHING", project.workspaceId(), user.id());
        jdbc.update("INSERT INTO project_members (project_id, user_id, role) VALUES (?, ?, ?)",
                project.projectId(), user.id(), role);
    }

    void removeFromProject(User user, TenantScope project) {
        jdbc.update("DELETE FROM project_members WHERE project_id = ? AND user_id = ?", project.projectId(), user.id());
    }

    void cleanUp() {
        users.forEach(id -> jdbc.update("DELETE FROM users WHERE id = ?", id));
    }
}
