package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.security.JwtService;
import com.faultlens.api.workspace.MembershipService;
import com.faultlens.api.workspace.ProjectAccess;
import com.faultlens.api.workspace.UserProject;
import com.faultlens.common.tenant.TenantScope;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** Who may use which project, against the real tables. */
class MembershipServiceIT extends AbstractIntegrationTest {
    @Autowired
    private MembershipService memberships;
    private final JdbcTemplate jdbc = ownerJdbc();
    @Autowired
    private JwtService jwt;

    private TenantFixture tenants;
    private long workspace;
    private TenantScope project;

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(jdbc, jwt);
        workspace = tenants.workspace();
        project = tenants.project(workspace);
    }

    @AfterEach
    void cleanUp() {
        tenants.cleanUp();
    }

    private void assertRole(User user, TenantScope target, String role) {
        assertThat(memberships.access(user.id(), target.projectId()))
                .contains(new ProjectAccess(target.workspaceId(), target.projectId(), role));
    }

    private void assertNoAccess(User user, TenantScope target) {
        assertThat(memberships.access(user.id(), target.projectId())).isEmpty();
    }

    @Test
    void ownersAndAdminsAreAdminInEveryProjectOfTheirWorkspace() {
        TenantScope second = tenants.project(workspace);
        for (String role : List.of("OWNER", "ADMIN")) {
            User user = tenants.workspaceMember(workspace, role);
            assertRole(user, project, "ADMIN");
            assertRole(user, second, "ADMIN");
        }
    }

    @Test
    void aWorkspaceAdminsProjectRoleDoesNotLowerTheirAccess() {
        User admin = tenants.workspaceMember(workspace, "ADMIN");
        tenants.joinProject(admin, project, "VIEWER");

        assertRole(admin, project, "ADMIN");
    }

    @Test
    void membersHaveTheirProjectRoleInThatProjectOnly() {
        TenantScope second = tenants.project(workspace);
        for (String role : List.of("EDITOR", "VIEWER")) {
            User user = tenants.projectMember(project, role);
            assertRole(user, project, role);
            assertNoAccess(user, second);
        }
    }

    @Test
    void strangersAndMembersOfOtherWorkspacesHaveNoAccess() {
        long other = tenants.workspace();
        assertNoAccess(tenants.user("ADMIN"), project);
        assertNoAccess(tenants.workspaceMember(workspace, "MEMBER"), project);
        assertNoAccess(tenants.workspaceMember(other, "OWNER"), project);
        assertNoAccess(tenants.projectMember(tenants.project(other), "EDITOR"), project);
    }

    @Test
    void unknownProjectsAndDeletedWorkspacesGiveNoAccess() {
        User owner = tenants.workspaceMember(workspace, "OWNER");
        assertThat(memberships.access(owner.id(), Long.MAX_VALUE)).isEmpty();

        jdbc.update("UPDATE workspaces SET deleted_at = now() WHERE id = ?", workspace);

        assertNoAccess(owner, project);
    }

    @Test
    void aProjectMembershipWithoutTheWorkspaceGrantsNothing() {
        User user = tenants.projectMember(project, "EDITOR");
        jdbc.update("DELETE FROM workspace_members WHERE user_id = ?", user.id());

        assertNoAccess(user, project);
    }

    @Test
    void theBulkCheckAgreesWithTheSingleOne() {
        User member = tenants.projectMember(project, "VIEWER");
        User stranger = tenants.user("ADMIN");
        UserProject allowed = new UserProject(member.id(), project.projectId());

        assertThat(memberships.withAccess(List.of(allowed, allowed, new UserProject(stranger.id(), project.projectId()),
                new UserProject(member.id(), DEFAULT_PROJECT)))).containsExactly(allowed);
        assertThat(memberships.withAccess(List.of())).isEmpty();
    }
}
