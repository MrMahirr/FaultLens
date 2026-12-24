package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.security.JwtService;
import com.faultlens.common.tenant.TenantScope;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Integration tests for {@code GET /api/v1/workspaces} (P11 / 10): membership filtering, role
 * derivation, deleted-workspace exclusion, and strict cross-tenant isolation.
 */
class WorkspaceControllerIT extends AbstractIntegrationTest {
    @Autowired
    private JwtService jwt;

    private final JdbcTemplate owner = ownerJdbc();
    private TenantFixture tenants;

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(owner, jwt);
    }

    @AfterEach
    void cleanUp() {
        tenants.cleanUp();
    }

    @Test
    void ownerAndAdminSeeAllProjectsInWorkspaceWithAdminRoleAndNeverSeeOtherWorkspace() {
        long workspaceA = tenants.workspace();
        long workspaceB = tenants.workspace();
        TenantScope projectA1 = tenants.project(workspaceA);
        TenantScope projectA2 = tenants.project(workspaceA);
        TenantScope projectB1 = tenants.project(workspaceB);

        User ownerA = tenants.workspaceMember(workspaceA, "OWNER");
        User adminA = tenants.workspaceMember(workspaceA, "ADMIN");
        tenants.workspaceMember(workspaceB, "OWNER");

        for (User caller : List.of(ownerA, adminA)) {
            ResponseEntity<JsonNode> response = exchange(HttpMethod.GET, "/api/v1/workspaces", caller.token(), null);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);

            JsonNode data = response.getBody().at("/data");
            assertThat(data.size()).isEqualTo(1);

            JsonNode ws = data.get(0);
            assertThat(ws.at("/id").asLong()).isEqualTo(workspaceA);
            assertThat(ws.at("/slug").asText()).isNotBlank();
            assertThat(ws.at("/name").asText()).isNotBlank();
            assertThat(ws.at("/type").asText()).isEqualTo("COMPANY");
            assertThat(ws.at("/role").asText()).isEqualTo(caller == ownerA ? "OWNER" : "ADMIN");

            JsonNode projects = ws.at("/projects");
            assertThat(projects.size()).isEqualTo(2);
            assertThat(projects.get(0).at("/id").asLong()).isEqualTo(projectA1.projectId());
            assertThat(projects.get(0).at("/role").asText()).isEqualTo("ADMIN");
            assertThat(projects.get(1).at("/id").asLong()).isEqualTo(projectA2.projectId());
            assertThat(projects.get(1).at("/role").asText()).isEqualTo("ADMIN");

            // Structured, not a substring search: the ids and slugs actually returned are exactly the caller's.
            assertThat(projectIds(data)).containsExactly(projectA1.projectId(), projectA2.projectId());
            assertThat(workspaceIds(data)).containsExactly(workspaceA);
        }
    }

    @Test
    void memberSeesOnlyAssignedProjectsWithTheirProjectRole() {
        long workspaceA = tenants.workspace();
        TenantScope assignedEditor = tenants.project(workspaceA);
        TenantScope assignedViewer = tenants.project(workspaceA);
        TenantScope unassigned = tenants.project(workspaceA);

        User member = tenants.workspaceMember(workspaceA, "MEMBER");
        tenants.joinProject(member, assignedEditor, "EDITOR");
        tenants.joinProject(member, assignedViewer, "VIEWER");

        ResponseEntity<JsonNode> response = exchange(HttpMethod.GET, "/api/v1/workspaces", member.token(), null);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);

        JsonNode data = response.getBody().at("/data");
        assertThat(data.size()).isEqualTo(1);
        assertThat(data.get(0).at("/role").asText()).isEqualTo("MEMBER");

        JsonNode projects = data.get(0).at("/projects");
        assertThat(projects.size()).isEqualTo(2);
        assertThat(projects.get(0).at("/id").asLong()).isEqualTo(assignedEditor.projectId());
        assertThat(projects.get(0).at("/role").asText()).isEqualTo("EDITOR");
        assertThat(projects.get(1).at("/id").asLong()).isEqualTo(assignedViewer.projectId());
        assertThat(projects.get(1).at("/role").asText()).isEqualTo("VIEWER");
        assertThat(projectIds(data)).containsExactly(assignedEditor.projectId(), assignedViewer.projectId())
                .doesNotContain(unassigned.projectId());
        assertThat(slugs(projects)).doesNotHaveDuplicates().hasSize(2);
    }

    @Test
    void memberWithoutAssignedProjectsSeesWorkspaceWithEmptyProjectList() {
        long workspaceA = tenants.workspace();
        tenants.project(workspaceA);
        User member = tenants.workspaceMember(workspaceA, "MEMBER");

        ResponseEntity<JsonNode> response = exchange(HttpMethod.GET, "/api/v1/workspaces", member.token(), null);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);

        JsonNode data = response.getBody().at("/data");
        assertThat(data.size()).isEqualTo(1);
        assertThat(data.get(0).at("/id").asLong()).isEqualTo(workspaceA);
        assertThat(data.get(0).at("/projects")).isEmpty();
    }

    @Test
    void deletedWorkspacesAndOrphanProjectMembershipsAreExcluded() {
        long activeWorkspace = tenants.workspace();
        long deletedWorkspace = tenants.workspace();
        long removedFromWorkspace = tenants.workspace();
        TenantScope activeProject = tenants.project(activeWorkspace);
        tenants.project(deletedWorkspace);
        TenantScope orphanProject = tenants.project(removedFromWorkspace);

        User user = tenants.workspaceMember(activeWorkspace, "OWNER");
        tenants.joinWorkspace(user, deletedWorkspace, "OWNER");
        tenants.joinProject(user, orphanProject, "EDITOR");

        owner.update("UPDATE workspaces SET deleted_at = now() WHERE id = ?", deletedWorkspace);
        owner.update("DELETE FROM workspace_members WHERE workspace_id = ? AND user_id = ?",
                removedFromWorkspace, user.id());

        ResponseEntity<JsonNode> response = exchange(HttpMethod.GET, "/api/v1/workspaces", user.token(), null);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);

        JsonNode data = response.getBody().at("/data");
        assertThat(data.size()).isEqualTo(1);
        assertThat(data.get(0).at("/id").asLong()).isEqualTo(activeWorkspace);
        assertThat(data.get(0).at("/projects").size()).isEqualTo(1);
        assertThat(data.get(0).at("/projects").get(0).at("/id").asLong()).isEqualTo(activeProject.projectId());
    }

    @Test
    void foreignProjectHeaderIsIgnoredAndUnauthenticatedOrApiKeyRequestsAreRejected() {
        long workspaceA = tenants.workspace();
        long workspaceB = tenants.workspace();
        TenantScope projectA = tenants.project(workspaceA);
        TenantScope projectB = tenants.project(workspaceB);
        User ownerA = tenants.workspaceMember(workspaceA, "OWNER");

        // User-scoped endpoint works even if a foreign project header is attached, returning only A.
        ResponseEntity<JsonNode> withForeignHeader = exchangeInProject(
                projectB.projectId(), HttpMethod.GET, "/api/v1/workspaces", ownerA.token(), null);
        assertThat(withForeignHeader.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(withForeignHeader.getBody().at("/data").size()).isEqualTo(1);
        assertThat(withForeignHeader.getBody().at("/data").get(0).at("/id").asLong()).isEqualTo(workspaceA);

        // Anonymous request is 401.
        ResponseEntity<JsonNode> anonymous = exchange(HttpMethod.GET, "/api/v1/workspaces", null, null);
        assertThat(anonymous.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // API key cannot list user workspaces (403).
        ResponseEntity<JsonNode> keyCreated = exchangeInProject(projectA.projectId(), HttpMethod.POST,
                "/api/v1/api-keys", ownerA.token(),
                Map.of("name", "ws-probe-" + UUID.randomUUID(), "scopes", List.of("logs:read")));
        assertThat(keyCreated.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String apiKey = keyCreated.getBody().at("/data/token").asText();

        ResponseEntity<JsonNode> withApiKey = exchange(HttpMethod.GET, "/api/v1/workspaces", apiKey, null);
        assertThat(withApiKey.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    private static List<Long> workspaceIds(JsonNode workspaces) {
        return workspaces.valueStream().map(workspace -> workspace.at("/id").asLong()).toList();
    }

    private static List<Long> projectIds(JsonNode workspaces) {
        return workspaces.valueStream().flatMap(workspace -> workspace.at("/projects").valueStream())
                .map(project -> project.at("/id").asLong()).toList();
    }

    private static List<String> slugs(JsonNode projects) {
        return projects.valueStream().map(project -> project.at("/slug").asText()).toList();
    }
}
