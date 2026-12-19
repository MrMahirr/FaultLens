package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.account.AuthTokenService;
import com.faultlens.api.security.JwtService;
import com.faultlens.common.tenant.TenantScope;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Workspaces, projects, users and seeded tenant data for the isolation tests, written straight to
 * the tables with the owner connection: there is no workspace API yet. Every test gets its own and
 * removes its users again, as other ITs count them.
 */
final class TenantFixture {
    static final List<String> PROJECT_TABLES = List.of("log_sources", "log_entries", "log_groups",
            "log_group_comments", "log_group_events", "analyses", "alarms", "alarm_rules", "api_keys", "deployments");

    /** A signed-in user. The global role of the token is separate from the memberships on purpose. */
    record User(long id, String username, String token) {
    }

    /** An open invitation and the token of its link. */
    record Invited(long id, String token) {
    }

    /** One row per project-scoped table (and a second entry without source/pod) in one project. */
    record ProjectData(TenantScope project, String marker, long source, long entry, long neighbour, long group,
                       long comment, long event, long analysis, long alarm, long rule, long key, long deployment) {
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

    /** The permission for sources that read the server's own resources; off in a new workspace. */
    void allowHostSources(long workspaceId, boolean allowed) {
        jdbc.update("UPDATE workspaces SET allow_host_sources = ? WHERE id = ?", allowed, workspaceId);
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

    /** A platform administrator in the database (what the token's ADMIN claim alone does not make). */
    User platformAdmin() {
        User user = user("ADMIN");
        jdbc.update("UPDATE users SET role = 'ADMIN', platform_admin = true WHERE id = ?", user.id());
        return user;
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

    /** An open invitation of a fresh address, sent by {@code inviter}; there is no mail server in most suites. */
    Invited invitation(long workspaceId, User inviter) {
        String token = AuthTokenService.newRawToken();
        long id = jdbc.queryForObject("INSERT INTO workspace_invitations (workspace_id, email, role, token_hash, "
                + "invited_by, expires_at) VALUES (?, ?, 'MEMBER', ?, ?, now() + interval '7 days') RETURNING id",
                Long.class, workspaceId, unique("invited") + "@example.test", AuthTokenService.hash(token), inviter.id());
        return new Invited(id, token);
    }

    void removeFromProject(User user, TenantScope project) {
        jdbc.update("DELETE FROM project_members WHERE project_id = ? AND user_id = ?", project.projectId(), user.id());
    }

    /** Seeds one row of every project-scoped table for {@code project}. */
    ProjectData seedProjectData(TenantScope project) {
        return seedProjectData(project, null, "somebody");
    }

    /** Seeds one row of every project-scoped table, optionally attributing comments/events to an author. */
    ProjectData seedProjectData(TenantScope project, Long authorUserId, String authorName) {
        String marker = "iso-" + UUID.randomUUID();
        long source = insert(project, "log_sources", "name, type, config, enabled", "?, 'HTTP', '{}'::jsonb, true", marker);
        long group = insert(project, "log_groups", "fingerprint, first_message, severity, count, source_id, first_seen_at, last_seen_at",
                "?, ?, 'ERROR', 1, ?, now(), now()", marker, marker, source);
        long entry = insert(project, "log_entries", "message, severity, source_id, pod_name, group_id, timestamp",
                "?, 'ERROR', ?, 'pod', ?, now()", marker, source, group);
        long neighbour = insert(project, "log_entries", "message, severity, timestamp", "?, 'ERROR', now()", marker);
        long comment = insert(project, "log_group_comments", "group_id, author, author_user_id, body",
                "?, ?, ?, ?", group, authorName, authorUserId, marker);
        long event = insert(project, "log_group_events", "group_id, type, actor, actor_user_id, payload",
                "?, 'COMMENTED', ?, ?, jsonb_build_object('marker', ?::text)", group, authorName, authorUserId, marker);
        long analysis = insert(project, "analyses", "log_group_id, source_id, root_cause, engine_type, analyzed_at",
                "?, ?, ?, 'RULE_BASED', now()", group, source, marker);
        long rule = insert(project, "alarm_rules", "name, type, severity", "?, 'NEW_GROUP', 'ERROR'", marker);
        long alarm = insert(project, "alarms", "rule_name, severity, status, message, source_id, triggered_at",
                "?, 'CRITICAL', 'ACTIVE', ?, ?, now()", marker, marker, source);
        long key = insert(project, "api_keys", "name, prefix, secret_hash, scopes", "?, ?, 'hash', 'logs:ingest'",
                marker, UUID.randomUUID().toString().substring(0, 8));
        long deployment = insert(project, "deployments", "service_name, version, deployed_at", "?, '1.0', now()", marker);
        return new ProjectData(project, marker, source, entry, neighbour, group, comment, event, analysis, alarm, rule,
                key, deployment);
    }

    /** Seeds per-user notification preferences with a distinctive webhook marker for leak assertions. */
    void seedNotificationSettings(User user, String marker) {
        // Keep slack_enabled=false so live-alarm tests never send outbound HTTP requests to Slack,
        // while slack_webhook still carries a distinctive tenant marker returned by GET /settings/notifications.
        jdbc.update("""
                INSERT INTO notification_settings
                       (user_id, email_enabled, slack_enabled, slack_webhook, push_enabled, mobile_enabled,
                        webhook_enabled, webhook_url, updated_at)
                VALUES (?, true, false, ?, true, false, false, null, now())
                """, user.id(), "https://hooks.slack.com/services/T00000000/B00000000/" + marker);
    }

    /** Every project-scoped row of {@code project}, column by column, via the owner connection. */
    Map<String, String> snapshotProject(TenantScope project) {
        Map<String, String> rows = new LinkedHashMap<>();
        for (String table : PROJECT_TABLES) {
            rows.put(table, jdbc.queryForObject("select coalesce(jsonb_agg(to_jsonb(t) order by t.id)::text, 'none') from "
                    + table + " t where project_id = ?", String.class, project.projectId()));
            assertThat(rows.get(table)).as(table).isNotEqualTo("none");
        }
        return rows;
    }

    /** Every workspace, project, membership, user and notification-settings row of a tenant. */
    Map<String, String> snapshotTenantPlatformRows(TenantScope project, List<User> tenantUsers) {
        Map<String, String> rows = new LinkedHashMap<>();
        rows.put("workspaces", jdbc.queryForObject(
                "select coalesce(jsonb_agg(to_jsonb(t) order by t.id)::text, 'none') from workspaces t where id = ?",
                String.class, project.workspaceId()));
        rows.put("projects", jdbc.queryForObject(
                "select coalesce(jsonb_agg(to_jsonb(t) order by t.id)::text, 'none') from projects t where id = ?",
                String.class, project.projectId()));
        rows.put("workspace_members", jdbc.queryForObject(
                "select coalesce(jsonb_agg(to_jsonb(t) order by t.workspace_id, t.user_id)::text, 'none') "
                        + "from workspace_members t where workspace_id = ?",
                String.class, project.workspaceId()));
        rows.put("project_members", jdbc.queryForObject(
                "select coalesce(jsonb_agg(to_jsonb(t) order by t.project_id, t.user_id)::text, 'none') "
                        + "from project_members t where project_id = ?",
                String.class, project.projectId()));
        rows.put("workspace_invitations", jdbc.queryForObject(
                "select coalesce(jsonb_agg(to_jsonb(t) order by t.id)::text, 'none') "
                        + "from workspace_invitations t where workspace_id = ?",
                String.class, project.workspaceId()));
        Long[] userIds = tenantUsers.stream().map(User::id).toArray(Long[]::new);
        rows.put("users", jdbc.queryForObject(
                "select coalesce(jsonb_agg(to_jsonb(t) order by t.id)::text, 'none') from users t where id = any(?)",
                String.class, (Object) userIds));
        rows.put("notification_settings", jdbc.queryForObject(
                "select coalesce(jsonb_agg(to_jsonb(t) order by t.id)::text, 'none') "
                        + "from notification_settings t where user_id = any(?)",
                String.class, (Object) userIds));
        return rows;
    }

    private long insert(TenantScope project, String table, String columns, String values, Object... arguments) {
        List<Object> all = new ArrayList<>(List.of(project.workspaceId(), project.projectId()));
        all.addAll(Arrays.asList(arguments));
        return jdbc.queryForObject("insert into " + table + " (workspace_id, project_id, " + columns + ") values (?, ?, "
                + values + ") returning id", Long.class, all.toArray());
    }

    void cleanUp() {
        users.forEach(id -> jdbc.update("DELETE FROM users WHERE id = ?", id));
    }
}
