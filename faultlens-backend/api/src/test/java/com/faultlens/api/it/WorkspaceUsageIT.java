package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.security.JwtService;
import com.faultlens.common.tenant.DailyLineQuota;
import com.faultlens.common.tenant.TenantScope;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/**
 * {@code GET /api/v1/workspaces/{id}/usage} (P11 / 22): what the workspace holds against its limits, for its
 * owners and admins. Limits are set with the owner connection and put back after each test.
 */
class WorkspaceUsageIT extends AbstractIntegrationTest {
    private static final List<String> LIMIT_COLUMNS = List.of("quota_company_daily_lines", "quota_company_projects",
            "quota_company_members", "quota_company_sources");

    @Autowired
    private JwtService jwt;
    @Autowired
    private DailyLineQuota lines;
    @Autowired
    private StringRedisTemplate redis;

    private final JdbcTemplate owner = ownerJdbc();
    private final List<Long> workspaces = new ArrayList<>();
    private final List<Long> granted = new ArrayList<>();
    private Map<String, Object> savedLimits;
    private TenantFixture tenants;

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(owner, jwt);
        savedLimits = new LinkedHashMap<>(owner.queryForMap(
                "SELECT " + String.join(", ", LIMIT_COLUMNS) + " FROM system_settings ORDER BY id LIMIT 1"));
        owner.update("UPDATE system_settings SET quota_company_daily_lines = 1000, quota_company_projects = 4, "
                + "quota_company_members = 6, quota_company_sources = 8");
    }

    @AfterEach
    void cleanUp() {
        for (String column : LIMIT_COLUMNS) {
            owner.update("UPDATE system_settings SET " + column + " = ?", savedLimits.get(column));
        }
        granted.forEach(id -> owner.update("DELETE FROM platform_owners WHERE user_id = ?", id));
        tenants.cleanUp();
        for (Long id : workspaces) {
            owner.update("DELETE FROM log_sources WHERE workspace_id = ?", id);
            owner.update("DELETE FROM workspaces WHERE id = ?", id);
            redis.delete(redis.keys("faultlens:quota-*:" + id + ":*"));
        }
    }

    @Test
    void ownersAndAdminsSeeTheNumbersAgainstTheLimits() {
        long workspace = workspace();
        User workspaceOwner = tenants.workspaceMember(workspace, "OWNER");
        User admin = tenants.workspaceMember(workspace, "ADMIN");
        TenantScope project = tenants.project(workspace);
        tenants.project(workspace);
        seedSource(project);
        seedSource(project);
        seedSource(project);
        owner.update("INSERT INTO workspace_invitations (workspace_id, email, role, token_hash, expires_at) "
                + "VALUES (?, 'open@usage.test', 'MEMBER', ?, now() + interval '1 day')", workspace, hash());
        owner.update("INSERT INTO workspace_invitations (workspace_id, email, role, token_hash, expires_at) "
                + "VALUES (?, 'expired@usage.test', 'MEMBER', ?, now() - interval '1 day')", workspace, hash());
        lines.add(workspace, java.time.LocalDate.now(java.time.ZoneOffset.UTC), 250);

        for (User manager : List.of(workspaceOwner, admin)) {
            ResponseEntity<JsonNode> response = get("/api/v1/workspaces/" + workspace + "/usage", manager.token());

            assertThat(response.getStatusCode().value()).isEqualTo(200);
            JsonNode usage = response.getBody().at("/data");
            assertThat(usage.at("/unlimited").asBoolean()).isFalse();
            LocalDate tomorrow = LocalDate.now(ZoneOffset.UTC).plusDays(1);
            assertThat(Instant.parse(usage.at("/resets_at").asText()))
                    .isEqualTo(tomorrow.atStartOfDay(ZoneOffset.UTC).toInstant());
            assertThat(usage.at("/daily_lines/used").asLong()).isEqualTo(250);
            assertThat(usage.at("/daily_lines/limit").asLong()).isEqualTo(1000);
            assertThat(usage.at("/projects/used").asLong()).isEqualTo(2);
            assertThat(usage.at("/projects/limit").asLong()).isEqualTo(4);
            // Two members and the one invitation that has not expired.
            assertThat(usage.at("/members/used").asLong()).isEqualTo(3);
            assertThat(usage.at("/members/limit").asLong()).isEqualTo(6);
            assertThat(usage.at("/sources/used").asLong()).isEqualTo(3);
            assertThat(usage.at("/sources/limit").asLong()).isEqualTo(8);
        }
    }

    @Test
    void aSuperOwnersWorkspaceIsUnlimitedAndWithoutLimits() {
        long workspace = workspace();
        User workspaceOwner = tenants.workspaceMember(workspace, "OWNER");
        owner.update("INSERT INTO platform_owners (user_id) VALUES (?)", workspaceOwner.id());
        granted.add(workspaceOwner.id());
        lines.add(workspace, java.time.LocalDate.now(java.time.ZoneOffset.UTC), 5);

        JsonNode usage = get("/api/v1/workspaces/" + workspace + "/usage", workspaceOwner.token()).getBody().at("/data");

        assertThat(usage.at("/unlimited").asBoolean()).isTrue();
        assertThat(usage.at("/daily_lines/used").asLong()).isEqualTo(5);
        for (String kind : List.of("daily_lines", "projects", "members", "sources")) {
            assertThat(usage.at("/" + kind + "/limit").isNull()).as(kind).isTrue();
        }
        assertThat(usage.at("/members/used").asLong()).isEqualTo(1);
    }

    @Test
    void aMemberIsRefusedAndAStrangerDoesNotKnowTheWorkspace() {
        long workspace = workspace();
        tenants.workspaceMember(workspace, "OWNER");
        User member = tenants.workspaceMember(workspace, "MEMBER");
        User stranger = tenants.user("VIEWER");

        assertThat(get("/api/v1/workspaces/" + workspace + "/usage", member.token()).getStatusCode().value())
                .isEqualTo(403);
        assertThat(get("/api/v1/workspaces/" + workspace + "/usage", stranger.token()).getStatusCode().value())
                .isEqualTo(404);
        assertThat(get("/api/v1/workspaces/999999999/usage", stranger.token()).getStatusCode().value())
                .isEqualTo(404);
    }

    private long workspace() {
        long id = tenants.workspace();
        workspaces.add(id);
        return id;
    }

    private void seedSource(TenantScope project) {
        owner.update("INSERT INTO log_sources (workspace_id, project_id, name, type, config, enabled) "
                + "VALUES (?, ?, ?, 'HTTP', '{}'::jsonb, true)", project.workspaceId(), project.projectId(),
                "usage-" + UUID.randomUUID());
    }

    private static String hash() {
        return UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
    }
}
