package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.it.TenantFixture.Invited;
import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.quota.QuotaService;
import com.faultlens.api.security.JwtService;
import com.faultlens.common.tenant.TenantScope;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/**
 * What a workspace may hold (P11 / 22): projects, members plus open invitations, and sources, by the
 * limits of its type in {@code system_settings}. The limits are set with the owner connection and put
 * back after each test; a super owner's workspace has none.
 */
class QuotaIT extends AbstractIntegrationTest {
    private static final String CODE = "QUOTA_EXCEEDED";
    private static final String TEMPORARY = "temporary-pass-1";
    private static final List<String> LIMIT_COLUMNS = List.of("quota_personal_daily_lines", "quota_personal_projects",
            "quota_personal_members", "quota_personal_sources", "quota_company_daily_lines", "quota_company_projects",
            "quota_company_members", "quota_company_sources");

    @Autowired
    private JwtService jwt;
    @Autowired
    private QuotaService quota;

    private final JdbcTemplate owner = ownerJdbc();
    private final List<Long> workspaces = new ArrayList<>();
    private final List<Long> staff = new ArrayList<>();
    private final List<Long> granted = new ArrayList<>();
    private Map<String, Object> savedLimits;
    private TenantFixture tenants;

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(owner, jwt);
        savedLimits = new LinkedHashMap<>(owner.queryForMap(
                "SELECT " + String.join(", ", LIMIT_COLUMNS) + " FROM system_settings ORDER BY id LIMIT 1"));
    }

    @AfterEach
    void cleanUp() {
        for (String column : LIMIT_COLUMNS) {
            owner.update("UPDATE system_settings SET " + column + " = ?", savedLimits.get(column));
        }
        for (Long id : granted) {
            owner.update("DELETE FROM platform_owners WHERE user_id = ?", id);
        }
        staff.forEach(id -> owner.update("DELETE FROM users WHERE id = ?", id));
        tenants.cleanUp();
        for (Long id : workspaces) {
            owner.update("DELETE FROM log_sources WHERE workspace_id = ?", id);
            owner.update("DELETE FROM workspaces WHERE id = ?", id);
        }
    }

    @Test
    void projectsStopAtTheLimitAndOnlyLiveOnesCount() {
        limit("quota_company_projects", 2);
        Space full = space();
        Space other = space();

        ResponseEntity<JsonNode> second = createProject(full, "second");
        assertThat(second.getStatusCode().value()).as("second: " + second.getBody()).isEqualTo(201);
        assertQuotaExceeded(createProject(full, "third"));
        assertThat(count("projects", full.workspace)).isEqualTo(2);

        // Another workspace is unaffected, and a deleted project makes room again.
        assertThat(createProject(other, "second").getStatusCode().value()).isEqualTo(201);
        long secondId = second.getBody().at("/data/id").asLong();
        assertThat(exchange(HttpMethod.DELETE, "/api/v1/projects/" + secondId + "?confirm_name=second",
                full.owner.token(), null).getStatusCode().value()).isEqualTo(204);
        assertThat(createProject(full, "third").getStatusCode().value()).isEqualTo(201);
    }

    @Test
    void personalAndCompanyWorkspacesHaveTheirOwnLimits() {
        limit("quota_personal_projects", 1);
        limit("quota_company_projects", 2);
        Space personal = space();
        owner.update("UPDATE workspaces SET type = 'PERSONAL' WHERE id = ?", personal.workspace);
        Space company = space();

        assertQuotaExceeded(createProject(personal, "second"));
        assertThat(createProject(company, "second").getStatusCode().value()).isEqualTo(201);
        assertThat(quota.limitsOf(personal.workspace).orElseThrow().projects()).isEqualTo(1);
        assertThat(quota.limitsOf(company.workspace).orElseThrow().projects()).isEqualTo(2);
    }

    @Test
    void staffAccountsCountAsMembersAndOpenInvitationsHaveReservedTheirPlace() {
        limit("quota_company_members", 3);
        Space space = space();
        Invited expiring = tenants.invitation(space.workspace, space.owner);
        Invited revoked = tenants.invitation(space.workspace, space.owner);

        // The owner and two open invitations fill the three places.
        assertQuotaExceeded(createStaff(space));

        owner.update("UPDATE workspace_invitations SET created_at = now() - interval '8 days', "
                + "expires_at = now() - interval '1 day' WHERE id = ?", expiring.id());
        assertThat(createStaff(space).getStatusCode().value()).isEqualTo(201);
        assertQuotaExceeded(createStaff(space));

        owner.update("UPDATE workspace_invitations SET revoked_at = now() WHERE id = ?", revoked.id());
        assertThat(createStaff(space).getStatusCode().value()).isEqualTo(201);
        assertQuotaExceeded(createStaff(space));
        assertThat(count("workspace_members", space.workspace)).isEqualTo(3);
    }

    @Test
    void anInvitationIsNotAcceptedWhenTheWorkspaceIsFullButAMemberMayAcceptAgain() {
        limit("quota_company_members", 2);
        Space space = space();
        Invited invited = tenants.invitation(space.workspace, space.owner);
        User guest = tenants.user("VIEWER");
        String address = "guest-" + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        owner.update("UPDATE users SET email = ?, email_verified_at = now() WHERE id = ?", address, guest.id());
        owner.update("UPDATE workspace_invitations SET email = ? WHERE id = ?", address, invited.id());
        // Somebody joined meanwhile (by the operator, which no limit stops): the workspace is full.
        tenants.workspaceMember(space.workspace, "MEMBER");

        ResponseEntity<JsonNode> refused = exchange(HttpMethod.POST, "/api/v1/invitations/accept", guest.token(),
                Map.of("token", invited.token()));
        assertQuotaExceeded(refused);
        assertThat(count("workspace_members", space.workspace)).isEqualTo(2);

        limit("quota_company_members", 3);
        assertThat(exchange(HttpMethod.POST, "/api/v1/invitations/accept", guest.token(),
                Map.of("token", invited.token())).getStatusCode().value()).isEqualTo(200);
        limit("quota_company_members", 2);
        ResponseEntity<JsonNode> again = exchange(HttpMethod.POST, "/api/v1/invitations/accept", guest.token(),
                Map.of("token", invited.token()));
        assertThat(again.getStatusCode().value()).as("again: " + again.getBody()).isEqualTo(200);
        assertThat(count("workspace_members", space.workspace)).isEqualTo(3);
    }

    @Test
    void sourcesAreCountedOverAllProjectsOfTheWorkspaceDisabledOnesIncluded() {
        limit("quota_company_sources", 3);
        Space space = space();
        TenantScope second = tenants.project(space.workspace);
        Space other = space();
        seedSource(space.project, false);
        seedSource(space.project, true);

        assertThat(createSource(second.projectId(), space, false).getStatusCode().value()).isEqualTo(201);
        assertQuotaExceeded(createSource(space.project.projectId(), space, true));
        assertQuotaExceeded(createSource(second.projectId(), space, false));
        assertThat(createSource(other.project.projectId(), other, true).getStatusCode().value()).isEqualTo(201);
    }

    @Test
    void aLimitRaisedByAPlatformAdministratorOrInTheDatabaseCountsAtOnce() {
        limit("quota_company_projects", 2);
        Space space = space();
        assertThat(createProject(space, "second").getStatusCode().value()).isEqualTo(201);
        assertQuotaExceeded(createProject(space, "third"));

        ResponseEntity<JsonNode> current = get("/api/v1/platform/settings", adminToken());
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("log_retention_days", current.getBody().at("/data/log_retention_days").asInt());
        request.put("default_engine", current.getBody().at("/data/default_engine").asText());
        request.put("language", current.getBody().at("/data/language").asText());
        request.put("quotas", Map.of("company", Map.of("projects", 3)));
        ResponseEntity<JsonNode> updated = exchange(HttpMethod.PUT, "/api/v1/platform/settings", adminToken(), request);
        assertThat(updated.getStatusCode().value()).as("settings: " + updated.getBody()).isEqualTo(200);
        assertThat(createProject(space, "third").getStatusCode().value()).isEqualTo(201);
        assertQuotaExceeded(createProject(space, "fourth"));

        limit("quota_company_projects", 4);
        assertThat(createProject(space, "fourth").getStatusCode().value()).isEqualTo(201);
    }

    @Test
    void aWorkspaceOverALoweredLimitKeepsEverythingAndOnlyCannotAdd() {
        limit("quota_company_projects", 5);
        Space space = space();
        tenants.project(space.workspace);
        tenants.project(space.workspace);
        limit("quota_company_projects", 1);

        ResponseEntity<JsonNode> list = get("/api/v1/workspaces", space.owner.token());
        assertThat(list.getStatusCode().value()).isEqualTo(200);
        assertThat(count("projects", space.workspace)).isEqualTo(3);
        assertQuotaExceeded(createProject(space, "fourth"));
        limit("quota_company_projects", 3);
        assertQuotaExceeded(createProject(space, "fourth"));
        assertThat(count("projects", space.workspace)).isEqualTo(3);
    }

    @Test
    void aSuperOwnersWorkspaceIsUnlimitedUntilTheOwnershipMovesOn() {
        limit("quota_company_projects", 1);
        Space space = space();
        grant(space.owner);
        assertThat(quota.limitsOf(space.workspace)).isEmpty();

        assertThat(createProject(space, "second").getStatusCode().value()).isEqualTo(201);
        assertThat(createProject(space, "third").getStatusCode().value()).isEqualTo(201);

        User successor = tenants.workspaceMember(space.workspace, "ADMIN");
        owner.update("UPDATE workspace_members SET role = 'OWNER' WHERE workspace_id = ? AND user_id = ?",
                space.workspace, successor.id());
        owner.update("UPDATE workspace_members SET role = 'ADMIN' WHERE workspace_id = ? AND user_id = ?",
                space.workspace, space.owner.id());
        assertThat(quota.limitsOf(space.workspace)).isPresent();
        assertQuotaExceeded(createProject(space, "fourth"));
        assertThat(count("projects", space.workspace)).isEqualTo(3);
    }

    @Test
    void twoParallelCreatesOfTheLastFreeProjectGiveOneSuccessAndOneConflict() {
        limit("quota_company_projects", 2);
        Space space = space();

        List<ResponseEntity<JsonNode>> answers = inParallel(
                () -> createProject(space, "race-a"), () -> createProject(space, "race-b"));

        assertOneSuccessOneConflict(answers);
        assertThat(count("projects", space.workspace)).isEqualTo(2);
    }

    @Test
    void twoParallelCreatesOfTheLastFreeSourceGiveOneSuccessAndOneConflict() {
        limit("quota_company_sources", 2);
        Space space = space();
        seedSource(space.project, false);

        List<ResponseEntity<JsonNode>> answers = inParallel(
                () -> createSource(space.project.projectId(), space, false),
                () -> createSource(space.project.projectId(), space, false));

        assertOneSuccessOneConflict(answers);
        assertThat(owner.queryForObject("SELECT count(*) FROM log_sources WHERE workspace_id = ?", Long.class,
                space.workspace)).isEqualTo(2);
    }

    /* ── Helpers ────────────────────────────────────────────── */

    /** A company workspace with its owner and one project. */
    private record Space(long workspace, User owner, TenantScope project) {
    }

    private Space space() {
        long id = tenants.workspace();
        workspaces.add(id);
        User workspaceOwner = tenants.workspaceMember(id, "OWNER");
        return new Space(id, workspaceOwner, tenants.project(id));
    }

    private void limit(String column, int value) {
        assertThat(LIMIT_COLUMNS).contains(column);
        owner.update("UPDATE system_settings SET " + column + " = ?", value);
    }

    private void grant(User user) {
        owner.update("INSERT INTO platform_owners (user_id) VALUES (?)", user.id());
        granted.add(user.id());
    }

    private long count(String table, long workspace) {
        return owner.queryForObject("SELECT count(*) FROM " + table + " WHERE workspace_id = ?", Long.class, workspace);
    }

    private ResponseEntity<JsonNode> createProject(Space space, String name) {
        return exchange(HttpMethod.POST, "/api/v1/workspaces/" + space.workspace + "/projects", space.owner.token(),
                Map.of("name", name));
    }

    private ResponseEntity<JsonNode> createStaff(Space space) {
        String username = "qs" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        ResponseEntity<JsonNode> response = exchange(HttpMethod.POST, "/api/v1/workspaces/" + space.workspace + "/staff",
                space.owner.token(), Map.of("username", username, "role", "MEMBER", "project_roles", List.of(),
                        "temporary_password", TEMPORARY));
        if (response.getStatusCode().value() == 201) {
            staff.add(response.getBody().at("/data/user_id").asLong());
        }
        return response;
    }

    private ResponseEntity<JsonNode> createSource(long projectId, Space space, boolean enabled) {
        return exchangeInProject(projectId, HttpMethod.POST, "/api/v1/sources", space.owner.token(),
                Map.of("name", "quota-" + UUID.randomUUID(), "type", "HTTP", "config", "{}", "enabled", enabled));
    }

    private void seedSource(TenantScope project, boolean enabled) {
        owner.update("INSERT INTO log_sources (workspace_id, project_id, name, type, config, enabled) "
                + "VALUES (?, ?, ?, 'HTTP', '{}'::jsonb, ?)", project.workspaceId(), project.projectId(),
                "seed-" + UUID.randomUUID(), enabled);
    }

    @SafeVarargs
    private static List<ResponseEntity<JsonNode>> inParallel(Supplier<ResponseEntity<JsonNode>>... requests) {
        ExecutorService pool = Executors.newFixedThreadPool(requests.length);
        CyclicBarrier start = new CyclicBarrier(requests.length);
        try {
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            for (Supplier<ResponseEntity<JsonNode>> request : requests) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return request.get();
                }));
            }
            List<ResponseEntity<JsonNode>> answers = new ArrayList<>();
            for (Future<ResponseEntity<JsonNode>> future : futures) {
                answers.add(future.get());
            }
            return answers;
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        } finally {
            pool.shutdownNow();
        }
    }

    private static void assertOneSuccessOneConflict(List<ResponseEntity<JsonNode>> answers) {
        List<Integer> statuses = answers.stream().map(answer -> answer.getStatusCode().value()).sorted().toList();
        assertThat(statuses).as(answers.toString()).containsExactly(201, 409);
        answers.stream().filter(answer -> answer.getStatusCode().value() == 409).forEach(QuotaIT::assertQuotaExceeded);
    }

    private static void assertQuotaExceeded(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode().value()).as(String.valueOf(response.getBody())).isEqualTo(409);
        assertThat(response.getBody().at("/error/code").asText()).isEqualTo(CODE);
    }
}
