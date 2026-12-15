package com.faultlens.api.it;

import static com.faultlens.api.workspace.DefaultWorkspaceMembership.DEFAULT_PROJECT_ID;
import static com.faultlens.api.workspace.DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID;
import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.security.Roles;
import com.faultlens.api.workspace.ProjectRole;
import com.faultlens.api.workspace.WorkspaceRole;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import com.faultlens.api.service.UserService;

/** Exercises default workspace membership updates through the existing user API. */
class DefaultWorkspaceMembershipIT extends AbstractIntegrationTest {
    private final JdbcTemplate jdbc = ownerJdbc();

    @Autowired
    private UserService userService;

    @Test
    void roleChangesKeepDefaultMembershipsInSync() {
        String username = "membership-" + UUID.randomUUID().toString().substring(0, 8);
        var created = exchange(HttpMethod.POST, "/api/v1/platform/users", adminToken(),
                Map.of("username", username, "role", ProjectRole.VIEWER.name(), "password", "initial-pass-1"));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = created.getBody().at("/data/id").asLong();
        try {
            assertThat(jdbc.queryForObject("SELECT role FROM workspace_members WHERE workspace_id=? AND user_id=?",
                    String.class, DEFAULT_WORKSPACE_ID, id)).isEqualTo(WorkspaceRole.MEMBER.name());
            assertThat(jdbc.queryForObject("SELECT role FROM project_members WHERE project_id=? AND user_id=?",
                    String.class, DEFAULT_PROJECT_ID, id)).isEqualTo(ProjectRole.VIEWER.name());
            assertThat(jdbc.queryForObject("SELECT platform_admin FROM users WHERE id=?", Boolean.class, id)).isFalse();
            assertThat(jdbc.queryForObject("SELECT managed_by_workspace_id FROM users WHERE id=?", Long.class, id))
                    .isEqualTo(DEFAULT_WORKSPACE_ID);

            var admin = exchange(HttpMethod.PUT, "/api/v1/platform/users/" + id + "/role", adminToken(),
                    Map.of("role", Roles.ADMIN));
            assertThat(admin.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(jdbc.queryForObject("SELECT role FROM workspace_members WHERE workspace_id=? AND user_id=?",
                    String.class, DEFAULT_WORKSPACE_ID, id)).isEqualTo(WorkspaceRole.ADMIN.name());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM project_members WHERE project_id=? AND user_id=?",
                    Integer.class, DEFAULT_PROJECT_ID, id)).isZero();
            assertThat(jdbc.queryForObject("SELECT platform_admin FROM users WHERE id=?", Boolean.class, id)).isTrue();
            assertThat(jdbc.queryForObject("SELECT managed_by_workspace_id FROM users WHERE id=?", Long.class, id))
                    .isNull();

            exchange(HttpMethod.PUT, "/api/v1/platform/users/" + id + "/role", adminToken(),
                    Map.of("role", ProjectRole.VIEWER.name()));
            assertThat(jdbc.queryForObject("SELECT role FROM workspace_members WHERE workspace_id=? AND user_id=?",
                    String.class, DEFAULT_WORKSPACE_ID, id)).isEqualTo(WorkspaceRole.MEMBER.name());
            assertThat(jdbc.queryForObject("SELECT role FROM project_members WHERE project_id=? AND user_id=?",
                    String.class, DEFAULT_PROJECT_ID, id)).isEqualTo(ProjectRole.VIEWER.name());
            assertThat(jdbc.queryForObject("SELECT platform_admin FROM users WHERE id=?", Boolean.class, id)).isFalse();
            assertThat(jdbc.queryForObject("SELECT managed_by_workspace_id FROM users WHERE id=?", Long.class, id))
                    .isEqualTo(DEFAULT_WORKSPACE_ID);
        } finally {
            jdbc.update("DELETE FROM users WHERE id=?", id);
        }
    }

    @Test
    void deletingOwnerTransfersOwnershipToActingAdmin() {
        long originalOwnerId = defaultOwnerId();
        long candidateOwnerId = 0;
        long actingAdminId = 0;
        try {
            candidateOwnerId = createAdmin("owner-candidate-");
            actingAdminId = createAdmin("acting-admin-");
            setWorkspaceRole(originalOwnerId, WorkspaceRole.ADMIN);
            setWorkspaceRole(candidateOwnerId, WorkspaceRole.OWNER);

            var deleted = exchange(HttpMethod.DELETE, "/api/v1/platform/users/" + candidateOwnerId,
                    adminTokenForUser(actingAdminId), null);
            assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
            assertThat(workspaceRole(actingAdminId)).isEqualTo(WorkspaceRole.OWNER.name());
            assertExactlyOneOwner(actingAdminId);
        } finally {
            setWorkspaceRole(originalOwnerId, WorkspaceRole.OWNER);
            jdbc.update("DELETE FROM project_members WHERE user_id IN (?, ?)", candidateOwnerId, actingAdminId);
            jdbc.update("DELETE FROM workspace_members WHERE user_id IN (?, ?)", candidateOwnerId, actingAdminId);
            jdbc.update("DELETE FROM users WHERE id IN (?, ?)", candidateOwnerId, actingAdminId);
        }
    }

    @Test
    void demotingOwnerTransfersOwnershipToActingAdmin() {
        long originalOwnerId = defaultOwnerId();
        long targetOwnerId = 0;
        long actingAdminId = 0;
        try {
            targetOwnerId = createAdmin("role-change-owner-");
            actingAdminId = createAdmin("role-change-admin-");
            setWorkspaceRole(originalOwnerId, WorkspaceRole.ADMIN);
            setWorkspaceRole(targetOwnerId, WorkspaceRole.OWNER);
            var response = exchange(HttpMethod.PUT, "/api/v1/platform/users/" + targetOwnerId + "/role",
                    adminTokenForUser(actingAdminId), Map.of("role", ProjectRole.EDITOR.name()));
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(jdbc.queryForObject("SELECT role FROM users WHERE id=?", String.class, targetOwnerId))
                    .isEqualTo(ProjectRole.EDITOR.name());
            assertThat(jdbc.queryForObject("SELECT managed_by_workspace_id FROM users WHERE id=?", Long.class, targetOwnerId))
                    .isEqualTo(DEFAULT_WORKSPACE_ID);
            assertThat(workspaceRole(actingAdminId)).isEqualTo(WorkspaceRole.OWNER.name());
            assertExactlyOneOwner(actingAdminId);
        } finally {
            setWorkspaceRole(originalOwnerId, WorkspaceRole.OWNER);
            jdbc.update("DELETE FROM project_members WHERE user_id IN (?, ?)", targetOwnerId, actingAdminId);
            jdbc.update("DELETE FROM workspace_members WHERE user_id IN (?, ?)", targetOwnerId, actingAdminId);
            jdbc.update("DELETE FROM users WHERE id IN (?, ?)", targetOwnerId, actingAdminId);
        }
    }

    @Test
    void demotingAdminWhoOwnsAnotherWorkspaceLeavesManagedByWorkspaceNull() {
        long ownerAdminId = 0;
        Long extraWorkspaceId = null;
        try {
            ownerAdminId = createAdmin("ws-owner-demote-");
            String slug = "demote-" + UUID.randomUUID().toString().substring(0, 8);
            extraWorkspaceId = jdbc.queryForObject(
                    "INSERT INTO workspaces (slug, name, type) VALUES (?, ?, 'COMPANY') RETURNING id",
                    Long.class, slug, "Demote Test Workspace");
            jdbc.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, ?)",
                    extraWorkspaceId, ownerAdminId, WorkspaceRole.OWNER.name());

            var demoted = exchange(HttpMethod.PUT, "/api/v1/platform/users/" + ownerAdminId + "/role", adminToken(),
                    Map.of("role", ProjectRole.EDITOR.name()));
            assertThat(demoted.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(jdbc.queryForObject("SELECT platform_admin FROM users WHERE id=?", Boolean.class, ownerAdminId))
                    .isFalse();
            assertThat(jdbc.queryForObject("SELECT managed_by_workspace_id FROM users WHERE id=?", Long.class, ownerAdminId))
                    .isNull();
        } finally {
            if (extraWorkspaceId != null) {
                jdbc.update("DELETE FROM workspace_members WHERE workspace_id = ?", extraWorkspaceId);
                jdbc.update("DELETE FROM workspaces WHERE id = ?", extraWorkspaceId);
            }
            if (ownerAdminId != 0) {
                jdbc.update("DELETE FROM project_members WHERE user_id = ?", ownerAdminId);
                jdbc.update("DELETE FROM workspace_members WHERE user_id = ?", ownerAdminId);
                jdbc.update("DELETE FROM users WHERE id = ?", ownerAdminId);
            }
        }
    }

    @Test
    void newAdminBecomesOwnerWhenWorkspaceHasNoOwner() {
        long originalOwnerId = defaultOwnerId();
        long newAdminId = 0;
        try {
            setWorkspaceRole(originalOwnerId, WorkspaceRole.ADMIN);
            newAdminId = createAdmin("first-owner-");
            assertThat(workspaceRole(newAdminId)).isEqualTo(WorkspaceRole.OWNER.name());
            assertExactlyOneOwner(newAdminId);
        } finally {
            setWorkspaceRole(originalOwnerId, WorkspaceRole.OWNER);
            if (newAdminId != 0) {
                jdbc.update("DELETE FROM users WHERE id=?", newAdminId);
            }
        }
    }

    @Test
    void concurrentMutualDemotionsRejectTheActorWhoseRoleChangedWhileWaiting() throws Exception {
        long bootstrapOwnerId = defaultOwnerId();
        long ownerAId = 0;
        long adminBId = 0;
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            ownerAId = createAdmin("mutual-owner-");
            adminBId = createAdmin("mutual-admin-");
            setWorkspaceRole(bootstrapOwnerId, WorkspaceRole.ADMIN);
            setWorkspaceRole(ownerAId, WorkspaceRole.OWNER);

            long firstAdminId = ownerAId;
            long secondAdminId = adminBId;
            Future<Boolean> aDemotesB = executor.submit(
                    () -> attemptDemotion(secondAdminId, firstAdminId, ready, start));
            Future<Boolean> bDemotesA = executor.submit(
                    () -> attemptDemotion(firstAdminId, secondAdminId, ready, start));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            boolean firstSucceeded = aDemotesB.get(15, TimeUnit.SECONDS);
            boolean secondSucceeded = bDemotesA.get(15, TimeUnit.SECONDS);
            assertThat((firstSucceeded ? 1 : 0) + (secondSucceeded ? 1 : 0)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE role=?", Integer.class, Roles.ADMIN))
                    .isGreaterThanOrEqualTo(1);
            assertExactlyOneOwnerWithAdminRole();
        } finally {
            start.countDown();
            executor.shutdownNow();
            boolean terminated = false;
            try {
                terminated = executor.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            setWorkspaceRole(bootstrapOwnerId, WorkspaceRole.OWNER);
            jdbc.update("DELETE FROM project_members WHERE user_id IN (?, ?)", ownerAId, adminBId);
            jdbc.update("DELETE FROM workspace_members WHERE user_id IN (?, ?)", ownerAId, adminBId);
            jdbc.update("DELETE FROM users WHERE id IN (?, ?)", ownerAId, adminBId);
            assertThat(terminated).isTrue();
        }
    }

    private long defaultOwnerId() {
        return jdbc.queryForObject("SELECT user_id FROM workspace_members WHERE workspace_id=? AND role=?", Long.class,
                DEFAULT_WORKSPACE_ID, WorkspaceRole.OWNER.name());
    }

    private void assertExactlyOneOwner(long expectedOwnerId) {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM workspace_members WHERE workspace_id=? AND role=?",
                Integer.class, DEFAULT_WORKSPACE_ID, WorkspaceRole.OWNER.name())).isEqualTo(1);
        assertThat(defaultOwnerId()).isEqualTo(expectedOwnerId);
    }

    private void assertExactlyOneOwnerWithAdminRole() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM workspace_members WHERE workspace_id=? AND role=?",
                Integer.class, DEFAULT_WORKSPACE_ID, WorkspaceRole.OWNER.name())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT u.role FROM users u JOIN workspace_members wm ON wm.user_id=u.id "
                        + "WHERE wm.workspace_id=? AND wm.role=?", String.class,
                DEFAULT_WORKSPACE_ID, WorkspaceRole.OWNER.name())).isEqualTo(Roles.ADMIN);
    }

    private boolean attemptDemotion(long targetUserId, long actingUserId,
                                    CountDownLatch ready, CountDownLatch start) throws InterruptedException {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Timed out waiting for concurrent demotions to start");
        }
        try {
            userService.changeRole(targetUserId, ProjectRole.EDITOR.name(), actingUserId);
            return true;
        } catch (AccessDeniedException staleActor) {
            return false;
        }
    }

    private String workspaceRole(long userId) {
        return jdbc.queryForObject("SELECT role FROM workspace_members WHERE workspace_id=? AND user_id=?", String.class,
                DEFAULT_WORKSPACE_ID, userId);
    }

    private void setWorkspaceRole(long userId, WorkspaceRole role) {
        jdbc.update("UPDATE workspace_members SET role=? WHERE workspace_id=? AND user_id=?",
                role.name(), DEFAULT_WORKSPACE_ID, userId);
    }

    private long createAdmin(String prefix) {
        String username = prefix + UUID.randomUUID().toString().substring(0, 8);
        var created = exchange(HttpMethod.POST, "/api/v1/platform/users", adminToken(),
                Map.of("username", username, "role", Roles.ADMIN, "password", "initial-pass-1"));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return created.getBody().at("/data/id").asLong();
    }

    private String adminTokenForUser(long userId) {
        String username = jdbc.queryForObject("SELECT username FROM users WHERE id=?", String.class, userId);
        var login = login(username, "initial-pass-1");
        String restricted = login.getBody().at("/data/token").asText();
        var changed = exchange(HttpMethod.PUT, "/api/v1/auth/password", restricted,
                Map.of("current_password", "initial-pass-1", "new_password", "changed-pass-2"));
        return changed.getBody().at("/data/token").asText();
    }
}
