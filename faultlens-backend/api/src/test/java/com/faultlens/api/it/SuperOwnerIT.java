package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.account.AuthTokenService;
import com.faultlens.api.account.AuthTokenService.TokenType;
import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.security.JwtService;
import com.faultlens.api.workspace.SuperOwners;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import tools.jackson.databind.JsonNode;

/**
 * The account of a super owner (P11 / 22, V46) is protected: nobody else changes, resets, removes or
 * deletes it, nobody hands a workspace to it, and it does not delete itself until the right is revoked.
 * The right is granted by inserting into {@code platform_owners} with the owner connection (the
 * application role cannot, see {@link PlatformOwnersIT}).
 */
class SuperOwnerIT extends AbstractIntegrationTest {
    private static final String CODE = "SUPER_OWNER_PROTECTED";
    private static final String TEMPORARY = "temporary-pass-1";

    @Autowired
    private JwtService jwt;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private SuperOwners superOwners;
    @Autowired
    private AuthTokenService tokens;

    private final JdbcTemplate owner = ownerJdbc();
    private final List<Long> granted = new ArrayList<>();
    private final List<Long> workspaces = new ArrayList<>();
    private TenantFixture tenants;

    private long workspaceA;
    private User ownerA;

    @BeforeEach
    void setUp() {
        tenants = new TenantFixture(owner, jwt);
        workspaceA = workspace();
        ownerA = tenants.workspaceMember(workspaceA, "OWNER");
    }

    @AfterEach
    void cleanUp() {
        for (Long id : granted) {
            owner.update("DELETE FROM platform_owners WHERE user_id = ?", id);
        }
        tenants.cleanUp();
        for (Long id : workspaces) {
            owner.update("DELETE FROM workspaces WHERE id = ?", id);
        }
    }

    @Test
    void anotherPlatformAdminCannotChangeResetOrDeleteASuperOwner() {
        User superOwner = tenants.platformAdmin();
        grant(superOwner);
        String before = row(superOwner.id());

        assertError(exchange(HttpMethod.PUT, "/api/v1/platform/users/" + superOwner.id() + "/role", adminToken(),
                Map.of("role", "EDITOR")), "role change");
        assertError(exchange(HttpMethod.POST, "/api/v1/platform/users/" + superOwner.id() + "/reset-password",
                adminToken(), Map.of("password", "another-pass-123")), "password reset");
        assertError(exchange(HttpMethod.DELETE, "/api/v1/platform/users/" + superOwner.id(), adminToken(), null),
                "deletion");

        assertThat(row(superOwner.id())).isEqualTo(before);
    }

    @Test
    void aCompanyOwnerCannotResetThePasswordOfOrRemoveAStaffAccountThatIsASuperOwner() {
        User staff = tenants.workspaceMember(workspaceA, "MEMBER");
        owner.update("UPDATE users SET managed_by_workspace_id = ? WHERE id = ?", workspaceA, staff.id());
        grant(staff);
        String before = row(staff.id());

        assertError(exchange(HttpMethod.POST, member(staff) + "/reset-password", ownerA.token(),
                Map.of("temporary_password", TEMPORARY)), "reset");
        assertError(exchange(HttpMethod.DELETE, member(staff), ownerA.token(), null), "removal");

        assertThat(row(staff.id())).isEqualTo(before);
        assertThat(roleIn(workspaceA, staff.id())).isEqualTo("MEMBER");
    }

    @Test
    void aWorkspaceCannotBeHandedOverToASuperOwner() {
        User superOwner = tenants.workspaceMember(workspaceA, "ADMIN");
        grant(superOwner);

        assertError(exchange(HttpMethod.POST, "/api/v1/workspaces/" + workspaceA + "/transfer-ownership",
                ownerA.token(), Map.of("user_id", superOwner.id())), "transfer");

        assertThat(roleIn(workspaceA, ownerA.id())).isEqualTo("OWNER");
        assertThat(roleIn(workspaceA, superOwner.id())).isEqualTo("ADMIN");
    }

    @Test
    void aSuperOwnerWhoIsOnlyAMemberOfSomebodyElsesWorkspaceCanBeRemovedFromIt() {
        User superOwner = tenants.workspaceMember(workspaceA, "MEMBER");
        grant(superOwner);

        assertThat(exchange(HttpMethod.DELETE, member(superOwner), ownerA.token(), null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);

        assertThat(roleIn(workspaceA, superOwner.id())).isNull();
        assertThat(owner.queryForObject("SELECT deleted_at IS NULL FROM users WHERE id = ?", Boolean.class,
                superOwner.id())).isTrue();
        assertThat(superOwners.isSuperOwner(superOwner.id())).isTrue();
    }

    @Test
    void aSuperOwnerCannotDeleteTheirAccountUntilTheRightIsGone() {
        User superOwner = tenants.user("VIEWER");
        owner.update("UPDATE users SET password = ? WHERE id = ?", passwordEncoder.encode("owner-pass-123"),
                superOwner.id());
        grant(superOwner);
        String before = row(superOwner.id());

        assertError(exchange(HttpMethod.POST, "/api/v1/account/delete", superOwner.token(),
                Map.of("password", "owner-pass-123")), "self deletion");
        assertThat(row(superOwner.id())).isEqualTo(before);

        owner.update("DELETE FROM platform_owners WHERE user_id = ?", superOwner.id());
        assertThat(exchange(HttpMethod.POST, "/api/v1/account/delete", superOwner.token(),
                Map.of("password", "owner-pass-123")).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(owner.queryForObject("SELECT deleted_at IS NOT NULL FROM users WHERE id = ?", Boolean.class,
                superOwner.id())).isTrue();
    }

    @Test
    void theDeletionLinkOfAPasswordlessSuperOwnerIsRefusedAndNotUsedUp() {
        User superOwner = tenants.user("VIEWER");
        owner.update("UPDATE users SET password = NULL, activated_at = now() WHERE id = ?", superOwner.id());
        grant(superOwner);
        String link = tokens.issue(superOwner.id(), TokenType.ACCOUNT_DELETE);
        String before = row(superOwner.id());

        assertError(exchange(HttpMethod.POST, "/api/v1/account/delete/confirm", null, Map.of("token", link)),
                "deletion link");

        assertThat(row(superOwner.id())).isEqualTo(before);
        assertThat(owner.queryForObject("SELECT used_at IS NULL AND failed_attempts = 0 FROM auth_tokens "
                + "WHERE token_hash = ?", Boolean.class, AuthTokenService.hash(link))).isTrue();

        // Once the right is revoked the same link works.
        owner.update("DELETE FROM platform_owners WHERE user_id = ?", superOwner.id());
        ResponseEntity<JsonNode> confirmed = exchange(HttpMethod.POST, "/api/v1/account/delete/confirm", null,
                Map.of("token", link));
        assertThat(confirmed.getStatusCode().is2xxSuccessful()).as("%s", confirmed.getBody()).isTrue();
        assertThat(owner.queryForObject("SELECT deleted_at IS NOT NULL FROM users WHERE id = ?", Boolean.class,
                superOwner.id())).isTrue();
    }

    @Test
    void aClosedAccountWithALeftoverRowIsNoSuperOwner() {
        User account = tenants.user("VIEWER");
        grant(account);
        assertThat(superOwners.isSuperOwner(account.id())).isTrue();

        owner.update("UPDATE users SET deleted_at = now() WHERE id = ?", account.id());

        assertThat(owner.queryForObject("SELECT count(*) FROM platform_owners WHERE user_id = ?", Long.class,
                account.id())).isEqualTo(1);
        assertThat(superOwners.isSuperOwner(account.id())).isFalse();
    }

    @Test
    void aWorkspaceIsOwnedByASuperOwnerOnlyWhileTheyAreItsOwner() {
        User superOwner = tenants.workspaceMember(workspaceA, "OWNER");
        grant(superOwner);
        long other = workspace();
        tenants.joinWorkspace(superOwner, other, "MEMBER");

        assertThat(superOwners.ownsWorkspace(workspaceA)).isTrue();
        assertThat(superOwners.ownsWorkspace(other)).isFalse();

        owner.update("UPDATE workspace_members SET role = 'ADMIN' WHERE workspace_id = ? AND user_id = ?",
                workspaceA, superOwner.id());
        assertThat(superOwners.ownsWorkspace(workspaceA)).isFalse();
        assertThat(superOwners.ownsWorkspace(other)).isFalse();

        owner.update("UPDATE workspace_members SET role = 'OWNER' WHERE workspace_id = ? AND user_id = ?",
                workspaceA, superOwner.id());
        assertThat(superOwners.ownsWorkspace(workspaceA)).isTrue();
        owner.update("UPDATE users SET deleted_at = now() WHERE id = ?", superOwner.id());
        assertThat(superOwners.ownsWorkspace(workspaceA)).isFalse();
    }

    /* ── Helpers ────────────────────────────────────────────── */

    private long workspace() {
        long id = tenants.workspace();
        workspaces.add(id);
        return id;
    }

    private void grant(User user) {
        owner.update("INSERT INTO platform_owners (user_id) VALUES (?)", user.id());
        granted.add(user.id());
    }

    private String row(long userId) {
        return owner.queryForObject("SELECT to_jsonb(u)::text FROM users u WHERE id = ?", String.class, userId);
    }

    private String roleIn(long workspace, long userId) {
        return owner.query("SELECT role FROM workspace_members WHERE workspace_id = ? AND user_id = ?",
                rs -> rs.next() ? rs.getString(1) : null, workspace, userId);
    }

    private String member(User user) {
        return "/api/v1/workspaces/" + workspaceA + "/members/" + user.id();
    }

    private static void assertError(ResponseEntity<JsonNode> response, String context) {
        assertThat(response.getStatusCode().value()).as(context + ": " + response.getBody()).isEqualTo(403);
        assertThat(response.getBody().at("/error/code").asText()).as(context).isEqualTo(CODE);
    }
}
