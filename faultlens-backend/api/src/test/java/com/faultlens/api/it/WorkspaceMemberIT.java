package com.faultlens.api.it;

import static com.faultlens.api.workspace.DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID;
import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.account.AuthProperties;
import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.security.JwtService;
import com.faultlens.common.tenant.TenantScope;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import tools.jackson.databind.JsonNode;

/**
 * Workspace members and staff accounts (P11 / 18): one test per rule of the plan, the tenancy leaks
 * (a manager of one workspace acting on another's members and projects) and the races between an
 * ownership transfer and a removal. Everything goes through HTTP as the restricted database role.
 */
class WorkspaceMemberIT extends AbstractIntegrationTest {
    private static final String STAFF = "wmit-";
    private static final String TEMPORARY = "temporary-pass-1";

    @Autowired
    private JwtService jwt;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private AuthProperties authProperties;

    private final JdbcTemplate owner = ownerJdbc();
    private final List<Long> createdUsers = new ArrayList<>();
    private TenantFixture tenants;

    /** Company workspace A with two projects and one member of each role; B is another tenant. */
    private long workspaceA;
    private TenantScope projectA1;
    private TenantScope projectA2;
    private User ownerA;
    private User adminA;
    private User memberA;
    private long workspaceB;
    private TenantScope projectB;
    private User ownerB;
    private User memberB;

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(owner, jwt);
        workspaceA = tenants.workspace();
        projectA1 = tenants.project(workspaceA);
        projectA2 = tenants.project(workspaceA);
        ownerA = tenants.workspaceMember(workspaceA, "OWNER");
        adminA = tenants.workspaceMember(workspaceA, "ADMIN");
        memberA = tenants.projectMember(projectA1, "EDITOR");
        workspaceB = tenants.workspace();
        projectB = tenants.project(workspaceB);
        ownerB = tenants.workspaceMember(workspaceB, "OWNER");
        memberB = tenants.projectMember(projectB, "VIEWER");
    }

    @AfterEach
    void cleanUp() {
        for (Long id : createdUsers) {
            owner.update("DELETE FROM users WHERE id = ?", id);
        }
        owner.update("DELETE FROM users WHERE managed_by_workspace_id IN (?, ?)", workspaceA, workspaceB);
        owner.update("DELETE FROM users WHERE username LIKE ?", STAFF + "%");
        tenants.cleanUp();
        owner.update("DELETE FROM projects WHERE workspace_id IN (?, ?)", workspaceA, workspaceB);
        owner.update("DELETE FROM workspaces WHERE id IN (?, ?)", workspaceA, workspaceB);
    }

    /* ── Listing ────────────────────────────────────────────── */

    @Test
    void managersListTheMembersWithTheirRolesAndProjectRoles() {
        ResponseEntity<JsonNode> listed = send(HttpMethod.GET, members(workspaceA), adminA, null);

        assertThat(listed.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<Long, JsonNode> byId = new java.util.HashMap<>();
        listed.getBody().at("/data").forEach(node -> byId.put(node.at("/user_id").asLong(), node));
        assertThat(byId.keySet()).containsExactlyInAnyOrder(ownerA.id(), adminA.id(), memberA.id());
        assertThat(byId.get(ownerA.id()).at("/role").asText()).isEqualTo("OWNER");
        assertThat(byId.get(memberA.id()).at("/username").asText()).isEqualTo(memberA.username());
        assertThat(byId.get(memberA.id()).at("/managed").asBoolean()).isFalse();
        assertThat(byId.get(memberA.id()).at("/project_roles/0/project_id").asLong()).isEqualTo(projectA1.projectId());
        assertThat(byId.get(memberA.id()).at("/project_roles/0/role").asText()).isEqualTo("EDITOR");
        assertThat(byId.get(memberA.id()).at("/joined_at").isMissingNode()).isFalse();

        assertError(send(HttpMethod.GET, members(workspaceA), memberA, null), HttpStatus.FORBIDDEN, "ACCESS_DENIED",
                "a member does not manage the workspace");
        assertError(send(HttpMethod.GET, members(workspaceA), ownerB, null), HttpStatus.NOT_FOUND,
                "WORKSPACE_NOT_FOUND", "a stranger");
    }

    /* ── Staff accounts ─────────────────────────────────────── */

    @Test
    void staffIsManagedByTheWorkspaceAndMustChangeThePasswordBeforeAnythingElse() {
        String username = staffName();
        ResponseEntity<JsonNode> created = createStaff(adminA, workspaceA, username, null, "MEMBER",
                List.of(Map.of("project_id", projectA1.projectId(), "role", "VIEWER")));

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode data = created.getBody().at("/data");
        long id = data.at("/user_id").asLong();
        assertThat(data.at("/username").asText()).isEqualTo(username);
        assertThat(data.at("/role").asText()).isEqualTo("MEMBER");
        assertThat(data.at("/managed").asBoolean()).isTrue();
        assertThat(data.at("/must_change_password").asBoolean()).isTrue();
        assertThat(created.getBody().toString()).doesNotContain(TEMPORARY);
        assertThat(owner.queryForMap("SELECT managed_by_workspace_id, must_change_password, activated_at IS NOT NULL "
                + "AS active, platform_admin, role FROM users WHERE id = ?", id))
                .containsEntry("managed_by_workspace_id", workspaceA)
                .containsEntry("must_change_password", true)
                .containsEntry("active", true)
                .containsEntry("platform_admin", false)
                .containsEntry("role", "VIEWER");

        ResponseEntity<JsonNode> login = login(username, TEMPORARY);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(login.getBody().at("/data/must_change_password").asBoolean()).isTrue();
        String restricted = login.getBody().at("/data/token").asText();

        // A session that still has to change its password can only change it, read the profile and sign out.
        assertError(exchange(HttpMethod.GET, "/api/v1/workspaces", restricted, null), HttpStatus.FORBIDDEN,
                "PASSWORD_CHANGE_REQUIRED", "workspaces");
        assertError(exchangeInProject(projectA1.projectId(), HttpMethod.GET, "/api/v1/logs", restricted, null),
                HttpStatus.FORBIDDEN, "PASSWORD_CHANGE_REQUIRED", "project data");
        assertError(exchange(HttpMethod.GET, members(workspaceA), restricted, null), HttpStatus.FORBIDDEN,
                "PASSWORD_CHANGE_REQUIRED", "members");
        assertThat(exchange(HttpMethod.GET, "/api/v1/auth/profile", restricted, null).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        ResponseEntity<JsonNode> changed = exchange(HttpMethod.PUT, "/api/v1/auth/password", restricted,
                Map.of("current_password", TEMPORARY, "new_password", "own-pass-123"));
        assertThat(changed.getStatusCode()).isEqualTo(HttpStatus.OK);
        String token = changed.getBody().at("/data/token").asText();

        JsonNode workspaces = exchange(HttpMethod.GET, "/api/v1/workspaces", token, null).getBody().at("/data");
        assertThat(workspaces).hasSize(1);
        assertThat(workspaces.at("/0/id").asLong()).isEqualTo(workspaceA);
        assertThat(workspaces.at("/0/projects")).hasSize(1);
        assertThat(workspaces.at("/0/projects/0/id").asLong()).isEqualTo(projectA1.projectId());
        assertThat(workspaces.at("/0/projects/0/role").asText()).isEqualTo("VIEWER");
        assertThat(exchangeInProject(projectA2.projectId(), HttpMethod.GET, "/api/v1/logs", token, null).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void staffAccountsAreOnlyMadeInCompanyWorkspaces() {
        long personal = owner.queryForObject("INSERT INTO workspaces (slug, name, type) VALUES (?, ?, 'PERSONAL') "
                + "RETURNING id", Long.class, "wmit-p-" + suffix(), "personal");
        try {
            tenants.joinWorkspace(ownerA, personal, "OWNER");
            assertError(createStaff(ownerA, personal, staffName(), null, "MEMBER", List.of()), HttpStatus.CONFLICT,
                    "COMPANY_WORKSPACE_REQUIRED", "personal workspace");
            assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE managed_by_workspace_id = ?", Long.class,
                    personal)).isZero();
        } finally {
            owner.update("DELETE FROM workspaces WHERE id = ?", personal);
        }
    }

    @Test
    void onlyOwnersAndAdminsCreateStaff() {
        assertError(createStaff(memberA, workspaceA, staffName(), null, "MEMBER", List.of()), HttpStatus.FORBIDDEN,
                "ACCESS_DENIED", "member");
        assertError(createStaff(ownerB, workspaceA, staffName(), null, "MEMBER", List.of()), HttpStatus.NOT_FOUND,
                "WORKSPACE_NOT_FOUND", "manager of another workspace");
        assertError(createStaff(ownerA, workspaceA, staffName(), null, "OWNER", List.of()),
                HttpStatus.UNPROCESSABLE_CONTENT, "VALIDATION_FAILED", "a second owner is made by a transfer");
        assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE managed_by_workspace_id = ?", Long.class,
                workspaceA)).isZero();
    }

    @Test
    void staffUsernamesFollowTheUsernamePolicy() {
        assertError(createStaff(ownerA, workspaceA, "admin", null, "MEMBER", List.of()), HttpStatus.BAD_REQUEST,
                "RESERVED_USERNAME", "reserved");
        assertError(createStaff(ownerA, workspaceA, "deleted-42", null, "MEMBER", List.of()), HttpStatus.BAD_REQUEST,
                "RESERVED_USERNAME", "name of a deleted account");
        assertError(createStaff(ownerA, workspaceA, "someone@corp.com", null, "MEMBER", List.of()),
                HttpStatus.BAD_REQUEST, "INVALID_USERNAME", "e-mail as username");
        assertError(createStaff(ownerA, workspaceA, memberB.username(), null, "MEMBER", List.of()),
                HttpStatus.CONFLICT, "USERNAME_TAKEN", "taken");
        assertError(createStaff(ownerA, workspaceA, staffName(), null, "MEMBER", List.of(), "short"),
                HttpStatus.BAD_REQUEST, "PASSWORD_TOO_SHORT", "temporary password policy");
        assertError(createStaff(ownerA, workspaceA, staffName(), null, "MEMBER", List.of(), "ş".repeat(40)),
                HttpStatus.BAD_REQUEST, "PASSWORD_TOO_LONG", "72 bytes");
        assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE managed_by_workspace_id = ?", Long.class,
                workspaceA)).isZero();
    }

    @Test
    void anEmailIsOptionalStoredAsPendingAndDoesNotRevealOrBlockExistingHolders() {
        String takenEmail = "wmit-taken-" + suffix() + "@corp.test";
        owner.update("UPDATE users SET email = ? WHERE id = ?", takenEmail, memberB.id());
        // Non-ASCII addresses are still rejected by EmailPolicy.
        assertError(createStaff(ownerA, workspaceA, staffName(), "wmit@gmaİl.com", "MEMBER", List.of()),
                HttpStatus.BAD_REQUEST, "INVALID_EMAIL", "non-ASCII");

        // An address already held by an activated account no longer answers 409 EMAIL_TAKEN: it goes
        // into pending_email and never displaces or reveals the existing holder.
        ResponseEntity<JsonNode> forTaken = createStaff(ownerA, workspaceA, staffName(),
                takenEmail.toUpperCase(Locale.ROOT), "MEMBER", List.of());
        assertThat(forTaken.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(forTaken.getBody().at("/data/email").isNull()).isTrue();
        assertThat(forTaken.getBody().at("/data/pending_email").asText()).isEqualTo(takenEmail);
        assertThat(owner.queryForObject("SELECT email FROM users WHERE id = ?", String.class, memberB.id()))
                .isEqualTo(takenEmail);

        // A registration that was never confirmed is left untouched until confirmation.
        String pendingEmail = "wmit-pending-" + suffix() + "@corp.test";
        long pending = owner.queryForObject("INSERT INTO users (username, email, password, role, activated_at) "
                + "VALUES (?, ?, 'x', 'VIEWER', NULL) RETURNING id", Long.class, STAFF + "pending-" + suffix(), pendingEmail);
        createdUsers.add(pending);
        ResponseEntity<JsonNode> created = createStaff(ownerA, workspaceA, staffName(),
                pendingEmail.toUpperCase(Locale.ROOT), "MEMBER", List.of());
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody().at("/data/email").isNull()).isTrue();
        assertThat(created.getBody().at("/data/pending_email").asText()).isEqualTo(pendingEmail);
        assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE id = ?", Long.class, pending)).isEqualTo(1L);
        assertThat(owner.queryForObject("SELECT email IS NULL AND email_verified_at IS NULL FROM users WHERE id = ?",
                Boolean.class, created.getBody().at("/data/user_id").asLong())).isTrue();

        ResponseEntity<JsonNode> withoutEmail = createStaff(ownerA, workspaceA, staffName(), null, "ADMIN", List.of());
        assertThat(withoutEmail.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(withoutEmail.getBody().at("/data/email").isNull()).isTrue();
        assertThat(withoutEmail.getBody().at("/data/pending_email").isNull()).isTrue();
        assertThat(withoutEmail.getBody().at("/data/role").asText()).isEqualTo("ADMIN");

        // Without a mail server (this IT has no SMTP configured), the staff account created with a
        // pending address still signs in, completes its forced password change, and keeps pending_email.
        String noMailUser = staffName();
        String noMailAddress = "wmit-nomail-" + suffix() + "@corp.test";
        ResponseEntity<JsonNode> noMailCreated = createStaff(ownerA, workspaceA, noMailUser, noMailAddress,
                "MEMBER", List.of());
        assertThat(noMailCreated.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(noMailCreated.getBody().at("/data/pending_email").asText()).isEqualTo(noMailAddress);
        String restricted = login(noMailUser, TEMPORARY).getBody().at("/data/token").asText();
        ResponseEntity<JsonNode> changed = exchange(HttpMethod.PUT, "/api/v1/auth/password", restricted,
                Map.of("current_password", TEMPORARY, "new_password", "own-nomail-123"));
        assertThat(changed.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode profile = get("/api/v1/auth/profile", changed.getBody().at("/data/token").asText()).getBody().at("/data");
        assertThat(profile.at("/email").isNull()).isTrue();
        assertThat(profile.at("/email_pending").asText()).isEqualTo(noMailAddress);
    }

    @Test
    void projectRolesMayOnlyNameProjectsOfThisWorkspace() {
        ResponseEntity<JsonNode> foreign = createStaff(ownerA, workspaceA, staffName(), null, "MEMBER",
                List.of(Map.of("project_id", projectB.projectId(), "role", "VIEWER")));
        ResponseEntity<JsonNode> unknown = createStaff(ownerA, workspaceA, staffName(), null, "MEMBER",
                List.of(Map.of("project_id", 999_999_999L, "role", "VIEWER")));
        assertError(foreign, HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "a project of another workspace");
        assertError(unknown, HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "an unknown project");
        assertThat(foreign.getBody().at("/error/message")).isEqualTo(unknown.getBody().at("/error/message"));

        TenantScope deleted = tenants.project(workspaceA);
        owner.update("UPDATE projects SET deleted_at = now() WHERE id = ?", deleted.projectId());
        assertError(createStaff(ownerA, workspaceA, staffName(), null, "MEMBER",
                List.of(Map.of("project_id", deleted.projectId(), "role", "VIEWER"))), HttpStatus.NOT_FOUND,
                "PROJECT_NOT_FOUND", "a deleted project");
        assertError(createStaff(ownerA, workspaceA, staffName(), null, "MEMBER",
                List.of(Map.of("project_id", projectA1.projectId(), "role", "VIEWER"),
                        Map.of("project_id", projectA1.projectId(), "role", "EDITOR"))), HttpStatus.BAD_REQUEST,
                "DUPLICATE_PROJECT", "the same project twice");
        assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE managed_by_workspace_id = ?", Long.class,
                workspaceA)).isZero();

        // The same for changing a member's projects.
        assertError(send(HttpMethod.PATCH, member(workspaceA, memberA.id()), ownerA,
                Map.of("project_roles", List.of(Map.of("project_id", projectB.projectId(), "role", "EDITOR")))),
                HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "patch with a foreign project");
        assertThat(owner.queryForObject("SELECT count(*) FROM project_members WHERE user_id = ? AND project_id = ?",
                Long.class, memberA.id(), projectB.projectId())).isZero();
    }

    @Test
    void aMissingProjectRoleIsAValidationError() {
        List<Map<String, Object>> withNull = Collections.singletonList(null);

        assertError(createStaff(ownerA, workspaceA, staffName(), null, "MEMBER", withNull),
                HttpStatus.UNPROCESSABLE_CONTENT, "VALIDATION_FAILED", "create with a null project role");
        Map<String, Object> patch = new java.util.HashMap<>();
        patch.put("project_roles", withNull);
        assertError(send(HttpMethod.PATCH, member(workspaceA, memberA.id()), ownerA, patch),
                HttpStatus.UNPROCESSABLE_CONTENT, "VALIDATION_FAILED", "patch with a null project role");
        assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE managed_by_workspace_id = ?", Long.class,
                workspaceA)).isZero();
        assertThat(owner.queryForList("SELECT project_id FROM project_members WHERE user_id = ?", Long.class,
                memberA.id())).containsExactly(projectA1.projectId());
    }

    @Test
    void theTemporaryPasswordCannotBeKeptAsTheNewOne() {
        String username = staffName();
        long staff = createStaff(ownerA, workspaceA, username, null, "MEMBER", List.of()).getBody()
                .at("/data/user_id").asLong();
        String restricted = login(username, TEMPORARY).getBody().at("/data/token").asText();

        assertError(exchange(HttpMethod.PUT, "/api/v1/auth/password", restricted,
                Map.of("current_password", TEMPORARY, "new_password", TEMPORARY)), HttpStatus.BAD_REQUEST,
                "PASSWORD_REUSED", "the temporary password again");
        assertThat(owner.queryForObject("SELECT must_change_password FROM users WHERE id = ?", Boolean.class, staff))
                .isTrue();
    }

    /* ── Password reset ─────────────────────────────────────── */

    @Test
    void resettingAStaffPasswordEndsItsSessionsDropsAPendingEmailChangeAndForcesAChange() {
        long staff = createdStaffWithOwnPassword(workspaceA, "own-pass-123");
        ResponseEntity<JsonNode> session = login(owner.queryForObject("SELECT username FROM users WHERE id = ?",
                String.class, staff), "own-pass-123");
        String refreshCookie = refreshCookie(session);
        owner.update("UPDATE users SET pending_email = ?, pending_email_requested_at = now() WHERE id = ?",
                "wmit-new-" + suffix() + "@corp.test", staff);

        assertThat(send(HttpMethod.POST, resetPath(workspaceA, staff), adminA, Map.of("temporary_password", TEMPORARY))
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        String username = owner.queryForObject("SELECT username FROM users WHERE id = ?", String.class, staff);
        assertThat(login(username, "own-pass-123").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        ResponseEntity<JsonNode> again = login(username, TEMPORARY);
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(again.getBody().at("/data/must_change_password").asBoolean()).isTrue();
        assertThat(refresh(refreshCookie).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(owner.queryForObject("SELECT pending_email IS NULL FROM users WHERE id = ?", Boolean.class, staff))
                .isTrue();
    }

    @Test
    void adminOfACannotResetPasswordOfInvitedMember() {
        String before = owner.queryForObject("SELECT password FROM users WHERE id = ?", String.class, memberA.id());

        assertError(send(HttpMethod.POST, resetPath(workspaceA, memberA.id()), adminA,
                Map.of("temporary_password", TEMPORARY)), HttpStatus.FORBIDDEN, "NOT_MANAGED", "invited member");

        // Nor that of an account another workspace manages, should it be a member here.
        long otherStaff = createdStaffWithOwnPassword(workspaceB, "own-pass-123");
        tenants.joinWorkspace(new User(otherStaff, "x", "x"), workspaceA, "MEMBER");
        assertError(send(HttpMethod.POST, resetPath(workspaceA, otherStaff), adminA,
                Map.of("temporary_password", TEMPORARY)), HttpStatus.FORBIDDEN, "NOT_MANAGED", "managed elsewhere");
        assertThat(owner.queryForObject("SELECT password FROM users WHERE id = ?", String.class, memberA.id()))
                .isEqualTo(before);
        assertError(send(HttpMethod.POST, resetPath(workspaceA, memberA.id()), memberA,
                Map.of("temporary_password", TEMPORARY)), HttpStatus.FORBIDDEN, "ACCESS_DENIED", "a member resets");
    }

    /* ── Removing members ───────────────────────────────────── */

    @Test
    void removingAManagedAccountClosesTheAccount() {
        long staff = createdStaffWithOwnPassword(workspaceA, "own-pass-123");
        String username = owner.queryForObject("SELECT username FROM users WHERE id = ?", String.class, staff);

        assertThat(send(HttpMethod.DELETE, member(workspaceA, staff), adminA, null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);

        assertThat(owner.queryForMap("SELECT username, deleted_at IS NOT NULL AS deleted, password IS NULL AS no_password, "
                + "managed_by_workspace_id FROM users WHERE id = ?", staff))
                .containsEntry("username", "deleted-" + staff)
                .containsEntry("deleted", true)
                .containsEntry("no_password", true);
        assertThat(owner.queryForObject("SELECT count(*) FROM workspace_members WHERE user_id = ?", Long.class, staff))
                .isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM project_members WHERE user_id = ?", Long.class, staff))
                .isZero();
        assertThat(login(username, "own-pass-123").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void removingAnInvitedMemberOnlyEndsTheMembership() {
        tenants.joinProject(memberA, projectB, "VIEWER"); // and a member of B as well

        assertThat(send(HttpMethod.DELETE, member(workspaceA, memberA.id()), ownerA, null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);

        assertThat(owner.queryForObject("SELECT deleted_at IS NULL FROM users WHERE id = ?", Boolean.class, memberA.id()))
                .isTrue();
        assertThat(owner.queryForList("SELECT workspace_id FROM workspace_members WHERE user_id = ?", Long.class,
                memberA.id())).containsExactly(workspaceB);
        assertThat(owner.queryForList("SELECT project_id FROM project_members WHERE user_id = ?", Long.class,
                memberA.id())).containsExactly(projectB.projectId());
        assertThat(exchangeInProject(projectA1.projectId(), HttpMethod.GET, "/api/v1/logs", memberA.token(), null)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void aMemberMayLeaveButAManagedAccountCannotLeaveItsCompany() {
        long staff = createdStaffWithOwnPassword(workspaceA, "own-pass-123");
        User staffUser = new User(staff, "staff", tokenOf(staff));
        assertError(send(HttpMethod.DELETE, member(workspaceA, staff), staffUser, null), HttpStatus.FORBIDDEN,
                "ACCOUNT_MANAGED", "a managed account leaving");
        assertError(send(HttpMethod.DELETE, member(workspaceA, adminA.id()), memberA, null), HttpStatus.FORBIDDEN,
                "ACCESS_DENIED", "a member removing somebody else");

        assertThat(send(HttpMethod.DELETE, member(workspaceA, memberA.id()), memberA, null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(owner.queryForObject("SELECT count(*) FROM workspace_members WHERE user_id = ? AND workspace_id = ?",
                Long.class, memberA.id(), workspaceA)).isZero();
        assertThat(owner.queryForObject("SELECT deleted_at IS NULL FROM users WHERE id = ?", Boolean.class, staff)).isTrue();
    }

    /* ── Owner protection ───────────────────────────────────── */

    @Test
    void anAdminCannotChangeRemoveOrResetTheOwner() {
        owner.update("UPDATE users SET managed_by_workspace_id = ? WHERE id = ?", workspaceA, ownerA.id());

        assertError(send(HttpMethod.PATCH, member(workspaceA, ownerA.id()), adminA, Map.of("role", "MEMBER")),
                HttpStatus.FORBIDDEN, "OWNER_PROTECTED", "change");
        assertError(send(HttpMethod.PATCH, member(workspaceA, ownerA.id()), adminA,
                Map.of("project_roles", List.of())), HttpStatus.FORBIDDEN, "OWNER_PROTECTED", "change projects");
        assertError(send(HttpMethod.DELETE, member(workspaceA, ownerA.id()), adminA, null),
                HttpStatus.FORBIDDEN, "OWNER_PROTECTED", "remove");
        assertError(send(HttpMethod.POST, resetPath(workspaceA, ownerA.id()), adminA,
                Map.of("temporary_password", TEMPORARY)), HttpStatus.FORBIDDEN, "OWNER_PROTECTED", "reset");
        assertError(send(HttpMethod.POST, transfer(workspaceA), adminA, Map.of("user_id", adminA.id())),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "take the workspace over");
        assertThat(roleIn(workspaceA, ownerA.id())).isEqualTo("OWNER");
        assertThat(owner.queryForObject("SELECT deleted_at IS NULL FROM users WHERE id = ?", Boolean.class, ownerA.id()))
                .isTrue();
    }

    @Test
    void onlyTheOwnerActsOnAnotherAdmin() {
        long staffAdmin = createStaff(ownerA, workspaceA, staffName(), null, "ADMIN", List.of()).getBody()
                .at("/data/user_id").asLong();
        String passwordBefore = owner.queryForObject("SELECT password FROM users WHERE id = ?", String.class, staffAdmin);

        assertError(send(HttpMethod.POST, resetPath(workspaceA, staffAdmin), adminA,
                Map.of("temporary_password", "another-temporary-1")), HttpStatus.FORBIDDEN, "ADMIN_PROTECTED", "reset");
        assertError(send(HttpMethod.DELETE, member(workspaceA, staffAdmin), adminA, null), HttpStatus.FORBIDDEN,
                "ADMIN_PROTECTED", "remove");
        assertError(send(HttpMethod.PATCH, member(workspaceA, staffAdmin), adminA, Map.of("role", "MEMBER")),
                HttpStatus.FORBIDDEN, "ADMIN_PROTECTED", "demote");
        User invitedAdmin = tenants.workspaceMember(workspaceA, "ADMIN");
        assertError(send(HttpMethod.DELETE, member(workspaceA, invitedAdmin.id()), adminA, null), HttpStatus.FORBIDDEN,
                "ADMIN_PROTECTED", "remove an invited admin");
        assertThat(owner.queryForObject("SELECT password FROM users WHERE id = ?", String.class, staffAdmin))
                .isEqualTo(passwordBefore);
        assertThat(roleIn(workspaceA, staffAdmin)).isEqualTo("ADMIN");
        assertThat(roleIn(workspaceA, invitedAdmin.id())).isEqualTo("ADMIN");

        // The owner may.
        assertThat(send(HttpMethod.POST, resetPath(workspaceA, staffAdmin), ownerA,
                Map.of("temporary_password", "another-temporary-1")).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(send(HttpMethod.DELETE, member(workspaceA, staffAdmin), ownerA, null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(owner.queryForObject("SELECT deleted_at IS NOT NULL FROM users WHERE id = ?", Boolean.class,
                staffAdmin)).isTrue();
    }

    @Test
    void theLastOwnerCannotLeaveBeRemovedOrDemoted() {
        assertError(send(HttpMethod.DELETE, member(workspaceA, ownerA.id()), ownerA, null), HttpStatus.CONFLICT,
                "LAST_OWNER", "leave");
        assertError(send(HttpMethod.PATCH, member(workspaceA, ownerA.id()), ownerA, Map.of("role", "ADMIN")),
                HttpStatus.CONFLICT, "LAST_OWNER", "demote self");
        assertThat(roleIn(workspaceA, ownerA.id())).isEqualTo("OWNER");

        // With a second owner the first may go.
        User secondOwner = tenants.workspaceMember(workspaceA, "OWNER");
        assertThat(send(HttpMethod.PATCH, member(workspaceA, ownerA.id()), secondOwner, Map.of("role", "ADMIN"))
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(roleIn(workspaceA, ownerA.id())).isEqualTo("ADMIN");
        assertError(send(HttpMethod.DELETE, member(workspaceA, secondOwner.id()), secondOwner, null),
                HttpStatus.CONFLICT, "LAST_OWNER", "now the last one");
    }

    /* ── Roles ──────────────────────────────────────────────── */

    @Test
    void roleChangesTakeEffectOnTheNextRequest() {
        assertThat(send(HttpMethod.GET, members(workspaceA), adminA, null).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(exchangeInProject(projectA2.projectId(), HttpMethod.GET, "/api/v1/logs", adminA.token(), null)
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<JsonNode> demoted = send(HttpMethod.PATCH, member(workspaceA, adminA.id()), ownerA,
                Map.of("role", "MEMBER", "project_roles", List.of(Map.of("project_id", projectA1.projectId(),
                        "role", "VIEWER"))));
        assertThat(demoted.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(demoted.getBody().at("/data/role").asText()).isEqualTo("MEMBER");

        // Same token, next request: the role of the membership decides, not the token.
        assertError(send(HttpMethod.GET, members(workspaceA), adminA, null), HttpStatus.FORBIDDEN, "ACCESS_DENIED",
                "no longer an admin");
        assertThat(exchangeInProject(projectA2.projectId(), HttpMethod.GET, "/api/v1/logs", adminA.token(), null)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertError(exchangeInProject(projectA1.projectId(), HttpMethod.DELETE, "/api/v1/analyses", adminA.token(), null),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "a viewer cannot clear the analyses");

        assertThat(send(HttpMethod.PATCH, member(workspaceA, memberA.id()), ownerA, Map.of("role", "ADMIN"))
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(send(HttpMethod.GET, members(workspaceA), memberA, null).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(exchangeInProject(projectA2.projectId(), HttpMethod.GET, "/api/v1/logs", memberA.token(), null)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void projectRolesOfAMemberAreReplaced() {
        ResponseEntity<JsonNode> changed = send(HttpMethod.PATCH, member(workspaceA, memberA.id()), adminA,
                Map.of("project_roles", List.of(Map.of("project_id", projectA2.projectId(), "role", "VIEWER"))));

        assertThat(changed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(changed.getBody().at("/data/project_roles")).hasSize(1);
        assertThat(exchangeInProject(projectA1.projectId(), HttpMethod.GET, "/api/v1/logs", memberA.token(), null)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(exchangeInProject(projectA2.projectId(), HttpMethod.GET, "/api/v1/logs", memberA.token(), null)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertError(send(HttpMethod.PATCH, member(workspaceA, memberA.id()), adminA, Map.of()), HttpStatus.BAD_REQUEST,
                "EMPTY_UPDATE", "nothing to change");
        assertError(send(HttpMethod.PATCH, member(workspaceA, memberA.id()), adminA, Map.of("role", "OWNER")),
                HttpStatus.UNPROCESSABLE_CONTENT, "VALIDATION_FAILED", "ownership is transferred, not set");
    }

    /* ── Ownership transfer ─────────────────────────────────── */

    @Test
    void theOwnerHandsTheWorkspaceOverAndStaysAnAdmin() {
        assertError(send(HttpMethod.POST, transfer(workspaceA), ownerA, Map.of("user_id", ownerB.id())),
                HttpStatus.NOT_FOUND, "MEMBER_NOT_FOUND", "not a member");
        assertError(send(HttpMethod.POST, transfer(workspaceA), ownerA, Map.of("user_id", ownerA.id())),
                HttpStatus.BAD_REQUEST, "CANNOT_TRANSFER_TO_SELF", "self");
        assertError(send(HttpMethod.POST, transfer(workspaceA), memberA, Map.of("user_id", memberA.id())),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "a member");

        assertThat(send(HttpMethod.POST, transfer(workspaceA), ownerA, Map.of("user_id", memberA.id())).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);

        assertThat(roleIn(workspaceA, memberA.id())).isEqualTo("OWNER");
        assertThat(roleIn(workspaceA, ownerA.id())).isEqualTo("ADMIN");
        assertThat(owners(workspaceA)).isEqualTo(1);
        assertError(send(HttpMethod.POST, transfer(workspaceA), ownerA, Map.of("user_id", adminA.id())),
                HttpStatus.FORBIDDEN, "ACCESS_DENIED", "no longer the owner");
    }

    @Test
    void aSoleOwnerCanDeleteTheirAccountOnceTheWorkspaceIsHandedOver() {
        owner.update("UPDATE users SET password = ? WHERE id = ?", passwordEncoder.encode("owner-pass-123"), ownerA.id());

        assertError(send(HttpMethod.POST, "/api/v1/account/delete", ownerA, Map.of("password", "owner-pass-123")),
                HttpStatus.CONFLICT, "OWNERSHIP_TRANSFER_REQUIRED", "still the only owner");
        assertThat(send(HttpMethod.POST, transfer(workspaceA), ownerA, Map.of("user_id", adminA.id())).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(send(HttpMethod.POST, "/api/v1/account/delete", ownerA, Map.of("password", "owner-pass-123"))
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(owners(workspaceA)).isEqualTo(1);
        assertThat(roleIn(workspaceA, adminA.id())).isEqualTo("OWNER");
    }

    @Test
    void aTransferAndARemovalOfTheSamePersonAtOnceLeaveExactlyOneOwner() throws Exception {
        for (int round = 0; round < 4; round++) {
            long staff = createdStaffWithOwnPassword(workspaceA, "own-pass-123");
            User currentOwner = currentOwner(workspaceA);
            User remover = round % 2 == 0 ? adminA : tenants.workspaceMember(workspaceA, "ADMIN");

            List<ResponseEntity<JsonNode>> results = race(
                    () -> send(HttpMethod.POST, transfer(workspaceA), currentOwner, Map.of("user_id", staff)),
                    () -> send(HttpMethod.DELETE, member(workspaceA, staff), remover, null));

            int transferred = results.get(0).getStatusCode().value();
            int removed = results.get(1).getStatusCode().value();
            assertThat(owners(workspaceA)).as("round %d: owners", round).isEqualTo(1);
            if (transferred == 204) {
                assertThat(removed).as("round %d: removal after the transfer", round).isEqualTo(403);
                assertThat(results.get(1).getBody().at("/error/code").asText()).isEqualTo("OWNER_PROTECTED");
                assertThat(roleIn(workspaceA, staff)).isEqualTo("OWNER");
                // Hand it back so the next round starts from a known owner.
                assertThat(send(HttpMethod.POST, transfer(workspaceA), new User(staff, "staff", tokenOf(staff)),
                        Map.of("user_id", currentOwner.id())).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
            } else {
                assertThat(transferred).as("round %d: transfer after the removal", round).isEqualTo(404);
                assertThat(removed).isEqualTo(204);
                assertThat(roleIn(workspaceA, staff)).isNull();
                assertThat(owner.queryForObject("SELECT deleted_at IS NOT NULL FROM users WHERE id = ?", Boolean.class,
                        staff)).isTrue();
            }
        }
    }

    @Test
    void twoTransfersAtOnceHaveOneWinner() throws Exception {
        List<ResponseEntity<JsonNode>> results = race(
                () -> send(HttpMethod.POST, transfer(workspaceA), ownerA, Map.of("user_id", adminA.id())),
                () -> send(HttpMethod.POST, transfer(workspaceA), ownerA, Map.of("user_id", memberA.id())));

        Set<Integer> statuses = new HashSet<>();
        results.forEach(result -> statuses.add(result.getStatusCode().value()));
        assertThat(statuses).containsExactlyInAnyOrder(204, 403);
        assertThat(owners(workspaceA)).isEqualTo(1);
        assertThat(roleIn(workspaceA, ownerA.id())).isEqualTo("ADMIN");
    }

    @Test
    void anAccountAnotherWorkspaceManagesCannotBecomeTheOwner() {
        long otherStaff = createdStaffWithOwnPassword(workspaceB, "own-pass-123");
        tenants.joinWorkspace(new User(otherStaff, "x", "x"), workspaceA, "MEMBER");

        assertError(send(HttpMethod.POST, transfer(workspaceA), ownerA, Map.of("user_id", otherStaff)),
                HttpStatus.CONFLICT, "ACCOUNT_MANAGED", "a staff account of another company");
        assertThat(roleIn(workspaceA, ownerA.id())).isEqualTo("OWNER");
        assertThat(roleIn(workspaceA, otherStaff)).isEqualTo("MEMBER");
        assertThat(managedBy(otherStaff)).isEqualTo(workspaceB);
    }

    @Test
    void aStaffAccountThatBecomesOwnerIsNoLongerManaged() {
        long staff = createStaff(ownerA, workspaceA, staffName(), null, "MEMBER", List.of()).getBody()
                .at("/data/user_id").asLong();

        assertThat(send(HttpMethod.POST, transfer(workspaceA), ownerA, Map.of("user_id", staff)).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);

        assertThat(roleIn(workspaceA, staff)).isEqualTo("OWNER");
        assertThat(managedBy(staff)).isNull();
        assertThat(owner.queryForObject("SELECT must_change_password FROM users WHERE id = ?", Boolean.class, staff))
                .isTrue();
        // Nobody manages an owner: the former owner, now an admin, cannot reset the account.
        assertError(send(HttpMethod.POST, resetPath(workspaceA, staff), ownerA, Map.of("temporary_password", TEMPORARY)),
                HttpStatus.FORBIDDEN, "NOT_MANAGED", "reset the new owner");
    }

    @Test
    void aPlatformRoleChangeCannotTakeAStaffAccountOutOfItsCompany() {
        long staff = createdStaffWithOwnPassword(workspaceA, "own-pass-123");

        for (String role : List.of("EDITOR", "ADMIN")) {
            assertError(exchange(HttpMethod.PUT, "/api/v1/platform/users/" + staff + "/role", adminToken(),
                    Map.of("role", role)), HttpStatus.CONFLICT, "ACCOUNT_MANAGED", "platform role " + role);
        }
        assertThat(owner.queryForMap("SELECT role, platform_admin, managed_by_workspace_id FROM users WHERE id = ?", staff))
                .containsEntry("role", "VIEWER")
                .containsEntry("platform_admin", false)
                .containsEntry("managed_by_workspace_id", workspaceA);
        assertThat(owner.queryForList("SELECT workspace_id FROM workspace_members WHERE user_id = ?", Long.class, staff))
                .containsExactly(workspaceA);
    }

    /**
     * The default workspace (task 17's known limit): its owner hands it over to a legacy member, who stops
     * being managed by it, and may then delete their account, unless they are the last platform administrator.
     */
    @Test
    void theOwnerOfTheDefaultWorkspaceHandsItOverAndThenDeletesTheirAccount() {
        long bootstrapOwner = currentOwner(DEFAULT_WORKSPACE_ID).id();
        long formerOwnerId = account("ADMIN", true, null, "owner-pass-123");
        long legacyId = account("VIEWER", false, DEFAULT_WORKSPACE_ID, "legacy-pass-123");
        owner.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, 'ADMIN')",
                DEFAULT_WORKSPACE_ID, formerOwnerId);
        owner.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, 'MEMBER')",
                DEFAULT_WORKSPACE_ID, legacyId);
        User formerOwner = new User(formerOwnerId, "former", tokenOf(formerOwnerId));
        User legacy = new User(legacyId, "legacy", tokenOf(legacyId));
        try {
            setDefaultWorkspaceRole(bootstrapOwner, "ADMIN");
            setDefaultWorkspaceRole(formerOwnerId, "OWNER");

            assertThat(send(HttpMethod.POST, transfer(DEFAULT_WORKSPACE_ID), formerOwner, Map.of("user_id", legacyId))
                    .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
            assertThat(roleIn(DEFAULT_WORKSPACE_ID, legacyId)).isEqualTo("OWNER");
            assertThat(roleIn(DEFAULT_WORKSPACE_ID, formerOwnerId)).isEqualTo("ADMIN");
            assertThat(managedBy(legacyId)).isNull();

            Long[] otherAdmins = owner.queryForList("SELECT id FROM users WHERE platform_admin AND deleted_at IS NULL "
                    + "AND id <> ?", Long.class, formerOwnerId).toArray(Long[]::new);
            owner.update("UPDATE users SET platform_admin = false WHERE id = ANY (?)", (Object) otherAdmins);
            try {
                assertError(send(HttpMethod.POST, "/api/v1/account/delete", formerOwner,
                        Map.of("password", "owner-pass-123")), HttpStatus.CONFLICT, "LAST_PLATFORM_ADMIN",
                        "the only platform administrator");
            } finally {
                owner.update("UPDATE users SET platform_admin = true WHERE id = ANY (?)", (Object) otherAdmins);
            }
            assertThat(send(HttpMethod.POST, "/api/v1/account/delete", formerOwner, Map.of("password", "owner-pass-123"))
                    .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
            assertThat(owner.queryForObject("SELECT deleted_at IS NOT NULL FROM users WHERE id = ?", Boolean.class,
                    formerOwnerId)).isTrue();

            // The new owner is an account of its own: it hands the workspace back and deletes itself.
            assertThat(send(HttpMethod.POST, transfer(DEFAULT_WORKSPACE_ID), legacy, Map.of("user_id", bootstrapOwner))
                    .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
            assertThat(send(HttpMethod.POST, "/api/v1/account/delete", legacy, Map.of("password", "legacy-pass-123"))
                    .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
            assertThat(owners(DEFAULT_WORKSPACE_ID)).isEqualTo(1);
            assertThat(roleIn(DEFAULT_WORKSPACE_ID, bootstrapOwner)).isEqualTo("OWNER");
        } finally {
            owner.update("UPDATE workspace_members SET role = 'ADMIN' WHERE workspace_id = ? AND role = 'OWNER' "
                    + "AND user_id <> ?", DEFAULT_WORKSPACE_ID, bootstrapOwner);
            setDefaultWorkspaceRole(bootstrapOwner, "OWNER");
        }
    }

    /* ── Tenancy ────────────────────────────────────────────── */

    @Test
    void aManagerOfAnotherWorkspaceIsToldTheWorkspaceDoesNotExist() {
        long staffA = createdStaffWithOwnPassword(workspaceA, "own-pass-123");
        Map<String, Object> before = membershipsOf(workspaceA);

        for (User stranger : List.of(ownerB, memberB)) {
            for (long workspace : List.of(workspaceA, 999_999_999L)) {
                assertError(send(HttpMethod.GET, members(workspace), stranger, null), HttpStatus.NOT_FOUND,
                        "WORKSPACE_NOT_FOUND", "list");
                assertError(createStaff(stranger, workspace, staffName(), null, "MEMBER", List.of()), HttpStatus.NOT_FOUND,
                        "WORKSPACE_NOT_FOUND", "create");
                assertError(send(HttpMethod.PATCH, member(workspace, staffA), stranger, Map.of("role", "ADMIN")),
                        HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "patch");
                assertError(send(HttpMethod.DELETE, member(workspace, staffA), stranger, null), HttpStatus.NOT_FOUND,
                        "WORKSPACE_NOT_FOUND", "delete");
                assertError(send(HttpMethod.POST, resetPath(workspace, staffA), stranger,
                        Map.of("temporary_password", TEMPORARY)), HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "reset");
                assertError(send(HttpMethod.POST, transfer(workspace), stranger, Map.of("user_id", ownerB.id())),
                        HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND", "transfer");
            }
        }
        assertThat(membershipsOf(workspaceA)).isEqualTo(before);
        assertThat(owner.queryForObject("SELECT deleted_at IS NULL FROM users WHERE id = ?", Boolean.class, staffA)).isTrue();
    }

    @Test
    void membersOfAnotherWorkspaceCannotBeReachedThroughOnesOwn() {
        long staffB = createdStaffWithOwnPassword(workspaceB, "own-pass-123");
        Map<String, Object> before = membershipsOf(workspaceB);
        String passwordBefore = owner.queryForObject("SELECT password FROM users WHERE id = ?", String.class, staffB);

        for (long foreign : List.of(staffB, memberB.id(), ownerB.id(), 999_999_999L)) {
            assertError(send(HttpMethod.PATCH, member(workspaceA, foreign), ownerA, Map.of("role", "ADMIN")),
                    HttpStatus.NOT_FOUND, "MEMBER_NOT_FOUND", "patch " + foreign);
            assertError(send(HttpMethod.DELETE, member(workspaceA, foreign), ownerA, null), HttpStatus.NOT_FOUND,
                    "MEMBER_NOT_FOUND", "delete " + foreign);
            assertError(send(HttpMethod.POST, resetPath(workspaceA, foreign), ownerA,
                    Map.of("temporary_password", TEMPORARY)), HttpStatus.NOT_FOUND, "MEMBER_NOT_FOUND", "reset " + foreign);
            assertError(send(HttpMethod.POST, transfer(workspaceA), ownerA, Map.of("user_id", foreign)),
                    HttpStatus.NOT_FOUND, "MEMBER_NOT_FOUND", "transfer " + foreign);
        }
        assertThat(membershipsOf(workspaceB)).isEqualTo(before);
        assertThat(owner.queryForObject("SELECT password FROM users WHERE id = ?", String.class, staffB))
                .isEqualTo(passwordBefore);
        assertThat(roleIn(workspaceA, ownerA.id())).isEqualTo("OWNER");
    }

    /* ── Rate limits ────────────────────────────────────────── */

    @Test
    void staffCreationAndPasswordResetsAreRateLimitedPerActor() {
        long createLimit = authProperties.getStaffCreateRateLimitPerHourPerActor();
        long resetLimit = authProperties.getMemberPasswordResetRateLimitPerHourPerActor();
        User actor = tenants.workspaceMember(workspaceA, "ADMIN");
        try {
            authProperties.setStaffCreateRateLimitPerHourPerActor(2);
            authProperties.setMemberPasswordResetRateLimitPerHourPerActor(1);
            assertThat(createStaff(actor, workspaceA, staffName(), null, "MEMBER", List.of()).getStatusCode())
                    .isEqualTo(HttpStatus.CREATED);
            ResponseEntity<JsonNode> second = createStaff(actor, workspaceA, staffName(), null, "MEMBER", List.of());
            assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            ResponseEntity<JsonNode> third = createStaff(actor, workspaceA, staffName(), null, "MEMBER", List.of());
            assertError(third, HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "third staff account");
            assertThat(third.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isNotBlank();

            long staff = second.getBody().at("/data/user_id").asLong();
            assertThat(send(HttpMethod.POST, resetPath(workspaceA, staff), actor, Map.of("temporary_password", TEMPORARY))
                    .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
            assertError(send(HttpMethod.POST, resetPath(workspaceA, staff), actor, Map.of("temporary_password", TEMPORARY)),
                    HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "second reset");
            // Another manager has a budget of their own.
            assertThat(send(HttpMethod.POST, resetPath(workspaceA, staff), ownerA, Map.of("temporary_password", TEMPORARY))
                    .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        } finally {
            authProperties.setStaffCreateRateLimitPerHourPerActor(createLimit);
            authProperties.setMemberPasswordResetRateLimitPerHourPerActor(resetLimit);
        }
    }

    /* ── Helpers ────────────────────────────────────────────── */

    private ResponseEntity<JsonNode> createStaff(User actor, long workspace, String username, String email, String role,
                                                 List<Map<String, Object>> projectRoles) {
        return createStaff(actor, workspace, username, email, role, projectRoles, TEMPORARY);
    }

    private ResponseEntity<JsonNode> createStaff(User actor, long workspace, String username, String email, String role,
                                                 List<Map<String, Object>> projectRoles, String password) {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("username", username);
        body.put("email", email);
        body.put("role", role);
        body.put("project_roles", projectRoles);
        body.put("temporary_password", password);
        ResponseEntity<JsonNode> response = send(HttpMethod.POST, "/api/v1/workspaces/" + workspace + "/staff", actor, body);
        if (response.getStatusCode() == HttpStatus.CREATED) {
            createdUsers.add(response.getBody().at("/data/user_id").asLong());
        }
        return response;
    }

    /** A staff account of the workspace that has already replaced its temporary password. */
    private long createdStaffWithOwnPassword(long workspace, String password) {
        User manager = workspace == workspaceA ? ownerA : ownerB;
        ResponseEntity<JsonNode> created = createStaff(manager, workspace, staffName(), null, "MEMBER", List.of());
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = created.getBody().at("/data/user_id").asLong();
        owner.update("UPDATE users SET password = ?, must_change_password = false WHERE id = ?",
                passwordEncoder.encode(password), id);
        return id;
    }

    /** An activated account with its own password, outside any test workspace. */
    private long account(String role, boolean platformAdmin, Long managedBy, String password) {
        long id = owner.queryForObject("INSERT INTO users (username, password, role, platform_admin, "
                + "managed_by_workspace_id, activated_at, must_change_password) VALUES (?, ?, ?, ?, ?, now(), false) "
                + "RETURNING id", Long.class, staffName(), passwordEncoder.encode(password), role, platformAdmin, managedBy);
        createdUsers.add(id);
        return id;
    }

    private void setDefaultWorkspaceRole(long userId, String role) {
        owner.update("UPDATE workspace_members SET role = ? WHERE workspace_id = ? AND user_id = ?", role,
                DEFAULT_WORKSPACE_ID, userId);
    }

    private Long managedBy(long userId) {
        return owner.queryForObject("SELECT managed_by_workspace_id FROM users WHERE id = ?", Long.class, userId);
    }

    private String tokenOf(long userId) {
        String username = owner.queryForObject("SELECT username FROM users WHERE id = ?", String.class, userId);
        return jwt.generateToken(userId, username, List.of("VIEWER"));
    }

    private User currentOwner(long workspace) {
        long id = owner.queryForObject("SELECT user_id FROM workspace_members WHERE workspace_id = ? AND role = 'OWNER'",
                Long.class, workspace);
        return new User(id, "owner", tokenOf(id));
    }

    private String roleIn(long workspace, long userId) {
        return owner.query("SELECT role FROM workspace_members WHERE workspace_id = ? AND user_id = ?",
                rs -> rs.next() ? rs.getString(1) : null, workspace, userId);
    }

    private long owners(long workspace) {
        return owner.queryForObject("SELECT count(*) FROM workspace_members WHERE workspace_id = ? AND role = 'OWNER'",
                Long.class, workspace);
    }

    private Map<String, Object> membershipsOf(long workspace) {
        return owner.queryForMap("""
                SELECT (SELECT coalesce(jsonb_agg(to_jsonb(wm) ORDER BY wm.user_id)::text, '')
                          FROM workspace_members wm WHERE wm.workspace_id = ?) AS members,
                       (SELECT coalesce(jsonb_agg(to_jsonb(pm) ORDER BY pm.project_id, pm.user_id)::text, '')
                          FROM project_members pm JOIN projects p ON p.id = pm.project_id WHERE p.workspace_id = ?) AS projects,
                       (SELECT coalesce(jsonb_agg(jsonb_build_array(u.id, u.password, u.deleted_at, u.role) ORDER BY u.id)::text, '')
                          FROM users u JOIN workspace_members wm ON wm.user_id = u.id WHERE wm.workspace_id = ?) AS users
                """, workspace, workspace, workspace);
    }

    @SafeVarargs
    private List<ResponseEntity<JsonNode>> race(Supplier<ResponseEntity<JsonNode>>... calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.length);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<CompletableFuture<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            for (Supplier<ResponseEntity<JsonNode>> call : calls) {
                futures.add(CompletableFuture.supplyAsync(() -> {
                    try {
                        start.await();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(ex);
                    }
                    return call.get();
                }, pool));
            }
            start.countDown();
            List<ResponseEntity<JsonNode>> results = new ArrayList<>();
            for (CompletableFuture<ResponseEntity<JsonNode>> future : futures) {
                results.add(future.get(60, java.util.concurrent.TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private ResponseEntity<JsonNode> refresh(String cookie) {
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.COOKIE, cookie);
        return rest.exchange("/api/v1/auth/refresh", HttpMethod.POST, new HttpEntity<>(null, headers), JsonNode.class);
    }

    private static String refreshCookie(ResponseEntity<?> response) {
        return response.getHeaders().get(HttpHeaders.SET_COOKIE).stream()
                .filter(header -> header.startsWith("faultlens_refresh="))
                .map(header -> header.substring(0, header.indexOf(';')))
                .findFirst().orElseThrow();
    }

    private ResponseEntity<JsonNode> send(HttpMethod method, String path, User user, Object body) {
        return exchange(method, path, user.token(), body);
    }

    private static String members(long workspace) {
        return "/api/v1/workspaces/" + workspace + "/members";
    }

    private static String member(long workspace, long userId) {
        return members(workspace) + "/" + userId;
    }

    private static String resetPath(long workspace, long userId) {
        return member(workspace, userId) + "/reset-password";
    }

    private static String transfer(long workspace) {
        return "/api/v1/workspaces/" + workspace + "/transfer-ownership";
    }

    private static String staffName() {
        return STAFF + suffix();
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private static void assertError(ResponseEntity<JsonNode> response, HttpStatusCode status, String code, String context) {
        assertThat(response.getStatusCode().value()).as(context + ": " + response.getBody()).isEqualTo(status.value());
        assertThat(response.getBody().at("/error/code").asText()).as(context).isEqualTo(code);
    }
}
