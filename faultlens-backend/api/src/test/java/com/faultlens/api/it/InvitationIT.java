package com.faultlens.api.it;

import static com.faultlens.api.workspace.DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID;
import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.account.AuthTokenService;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.workspace.WorkspaceProvisioner.ProvisionedWorkspace;
import com.faultlens.api.workspace.WorkspacePurgeJob;
import com.faultlens.api.workspace.WorkspaceType;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;

/**
 * Workspace invitations (P11 / 19): inviting, resending and revoking by the managers, and accepting or
 * registering with the token of the real mail. Every error code of the rules, and the races between
 * two requests for one invitation. Everything goes through HTTP as the restricted database role.
 */
class InvitationIT extends AbstractAccountIT {
    private static final Pattern INVITE_LINK = Pattern.compile("http://localhost:3000/invite#token=([A-Za-z0-9_-]+)");
    private static final String PASSWORD = "Invited-Pass-1!";
    private static final String INVITATIONS = "/api/v1/invitations/";

    @Autowired
    private UserAccountRepository users;
    @Autowired
    private WorkspacePurgeJob workspacePurgeJob;

    private long ownerId;
    private String ownerToken;
    private long workspace;
    private long project;

    private long originalPerWorkspace;
    private long originalPerEmail;
    private long originalPerIp;

    @BeforeEach
    void setUpWorkspace() {
        originalPerWorkspace = authProperties.getInvitationRateLimitPerDayPerWorkspace();
        originalPerEmail = authProperties.getInvitationRateLimitPerDayPerEmail();
        originalPerIp = authProperties.getInvitationRateLimitPerHourPerIp();
        // Invitations must not depend on public registration.
        authProperties.setRegistrationEnabled(false);
        String name = "inv-owner-" + shortId();
        ownerId = createActivatedUser(name, name + "@corp.test", PASSWORD, "en", null, true);
        ownerToken = tokenForUser(ownerId);
        ProvisionedWorkspace provisioned = provisionWorkspace(ownerId, name, WorkspaceType.COMPANY, "Acme " + shortId());
        workspace = provisioned.workspaceId();
        project = projectOf(workspace);
    }

    @AfterEach
    void restoreLimits() {
        authProperties.setInvitationRateLimitPerDayPerWorkspace(originalPerWorkspace);
        authProperties.setInvitationRateLimitPerDayPerEmail(originalPerEmail);
        authProperties.setInvitationRateLimitPerHourPerIp(originalPerIp);
        // The workspaces are removed before the accounts, and one may manage some.
        createdWorkspaces.forEach(id ->
                owner.update("UPDATE users SET managed_by_workspace_id = NULL WHERE managed_by_workspace_id = ?", id));
    }

    /* ── Accepting ──────────────────────────────────────────── */

    @ParameterizedTest
    @EnumSource(WorkspaceType.class)
    void anExistingAccountAcceptsAndGetsTheRoleAndTheProjects(WorkspaceType type) throws Exception {
        long target = workspace;
        if (type == WorkspaceType.PERSONAL) {
            target = provisionWorkspace(ownerId, "inv-personal", WorkspaceType.PERSONAL, "Mine " + shortId()).workspaceId();
        }
        long targetProject = projectOf(target);
        String email = email("partner");
        long partner = account("partner", email, true, null);

        ResponseEntity<JsonNode> created = invite(target, ownerToken, email, "MEMBER", projectRole(targetProject, "EDITOR"));

        assertThat(created.getStatusCode()).as("%s", created.getBody()).isEqualTo(HttpStatus.CREATED);
        JsonNode invitation = created.getBody().at("/data");
        assertThat(invitation.at("/email").asText()).isEqualTo(email);
        assertThat(invitation.at("/role").asText()).isEqualTo("MEMBER");
        assertThat(invitation.at("/status").asText()).isEqualTo("PENDING");
        assertThat(invitation.at("/project_roles/0/project_id").asLong()).isEqualTo(targetProject);
        assertThat(invitation.at("/project_roles/0/role").asText()).isEqualTo("EDITOR");
        assertThat(invitation.at("/invited_by").asText()).startsWith("inv-owner-");
        assertThat(Duration.between(Instant.now(), Instant.parse(invitation.at("/expires_at").asText())))
                .isBetween(Duration.ofDays(7).minusMinutes(5), Duration.ofDays(7));

        // The token is in the mail only: neither the answer nor the table has it.
        String token = tokenFromMail(email);
        assertThat(token).hasSize(43);
        assertThat(created.getBody().toString()).doesNotContain(token);
        assertThat(list(target, ownerToken).toString()).doesNotContain(token).doesNotContain(AuthTokenService.hash(token));
        assertThat(owner.queryForObject("SELECT to_jsonb(i)::text FROM workspace_invitations i WHERE id = ?", String.class,
                invitation.at("/id").asLong())).doesNotContain(token).contains(AuthTokenService.hash(token));

        JsonNode preview = preview(token).getBody().at("/data");
        assertThat(preview.at("/workspace_type").asText()).isEqualTo(type.name());
        assertThat(preview.at("/inviter_username").asText()).startsWith("inv-owner-");
        assertThat(preview.at("/email_masked").asText()).isEqualTo("p***@corp.test");
        assertThat(preview.at("/role").asText()).isEqualTo("MEMBER");
        assertThat(preview.at("/account_exists").asBoolean()).isTrue();
        assertThat(preview.at("/expires_at").asText()).isNotBlank();
        assertThat(preview.toString()).doesNotContain(email);

        ResponseEntity<JsonNode> accepted = accept(token, tokenForUser(partner));
        assertThat(accepted.getStatusCode()).as("%s", accepted.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(accepted.getBody().at("/data/id").asLong()).isEqualTo(target);
        assertThat(accepted.getBody().at("/data/role").asText()).isEqualTo("MEMBER");
        assertThat(accepted.getBody().at("/data/projects/0/id").asLong()).isEqualTo(targetProject);
        assertThat(accepted.getBody().at("/data/projects/0/role").asText()).isEqualTo("EDITOR");
        assertThat(roleIn(target, partner)).isEqualTo("MEMBER");
        assertThat(list(target, ownerToken)).as("accepted ones are not open").isEmpty();

        // A double click of the same account succeeds; for everybody else the token is used up.
        assertThat(accept(token, tokenForUser(partner)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(memberships(target, partner)).isEqualTo(1);
        long other = account("other", email("other"), true, null);
        assertError(accept(token, tokenForUser(other)), HttpStatus.BAD_REQUEST, "INVALID_TOKEN");
        assertError(preview(token), HttpStatus.BAD_REQUEST, "INVALID_TOKEN");
        // Once the membership is over, the old link is no way back in.
        owner.update("DELETE FROM workspace_members WHERE workspace_id = ? AND user_id = ?", target, partner);
        assertError(accept(token, tokenForUser(partner)), HttpStatus.BAD_REQUEST, "INVALID_TOKEN");
        assertThat(memberships(target, partner)).isZero();
    }

    @Test
    void acceptingNeedsTheVerifiedInvitedAddress() throws Exception {
        String token = inviteAndReadToken(email("a-partner"), "ADMIN");
        long someoneElse = account("else", email("else"), true, null);
        long withoutAddress = createActivatedUser("inv-none-" + shortId(), null, PASSWORD, null, null, false);

        for (long id : List.of(someoneElse, withoutAddress)) {
            ResponseEntity<JsonNode> refused = accept(token, tokenForUser(id));
            assertError(refused, HttpStatus.CONFLICT, "INVITATION_EMAIL_MISMATCH");
            assertThat(refused.getBody().at("/error/message").asText()).contains("a***@corp.test").doesNotContain("partner");
            assertThat(refused.getBody().at("/error/details/0").asText()).isEqualTo("a***@corp.test");
            assertThat(memberships(workspace, id)).isZero();
        }

        String unverifiedEmail = email("unverified");
        long unverified = account("unverified", unverifiedEmail, false, null);
        String unverifiedToken = inviteAndReadToken(unverifiedEmail, "MEMBER");
        assertError(accept(unverifiedToken, tokenForUser(unverified)), HttpStatus.CONFLICT, "EMAIL_NOT_VERIFIED");
        assertThat(memberships(workspace, unverified)).isZero();
        // Nothing was used up: after confirming the address the same link works.
        owner.update("UPDATE users SET email_verified_at = now() WHERE id = ?", unverified);
        assertThat(accept(unverifiedToken, tokenForUser(unverified)).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void aManagedAccountCannotAcceptWhateverItsAddress() throws Exception {
        long company = company();
        String email = email("managed");
        long managed = account("managed", email, true, company);
        String token = inviteAndReadToken(email, "MEMBER");
        String notTheirs = inviteAndReadToken(email("not-theirs"), "MEMBER");

        assertError(accept(token, tokenForUser(managed)), HttpStatus.CONFLICT, "ACCOUNT_MANAGED");
        assertError(accept(notTheirs, tokenForUser(managed)), HttpStatus.CONFLICT, "ACCOUNT_MANAGED");
        assertThat(memberships(workspace, managed)).isZero();
    }

    @Test
    void aMemberKeepsTheirRoleWhenAnInvitationIsAcceptedLate() throws Exception {
        String email = email("already");
        long partner = account("already", email, true, null);
        String token = inviteAndReadToken(email, "MEMBER");
        join(workspace, partner, "ADMIN");

        assertError(accept(token, tokenForUser(partner)), HttpStatus.CONFLICT, "ALREADY_MEMBER");
        assertThat(roleIn(workspace, partner)).isEqualTo("ADMIN");
    }

    /** Neither kind of credential gets past the filters, not even on the two public paths. */
    @Test
    void aTemporaryPasswordOrAnApiKeyIsNoWayToUseAnInvitation() throws Exception {
        String email = email("restricted");
        long restricted = account("restricted", email, true, null);
        owner.update("UPDATE users SET must_change_password = true WHERE id = ?", restricted);
        String token = inviteAndReadToken(email, "MEMBER");
        String mustChange = login(email, PASSWORD).getBody().at("/data/token").asText();
        ResponseEntity<JsonNode> key = exchangeInProject(project, HttpMethod.POST, "/api/v1/api-keys", ownerToken,
                Map.of("name", "invitation-probe", "scopes", List.of("logs:read")));
        assertThat(key.getStatusCode()).as("%s", key.getBody()).isEqualTo(HttpStatus.CREATED);

        for (Map.Entry<String, String> credential : Map.of(mustChange, "PASSWORD_CHANGE_REQUIRED",
                key.getBody().at("/data/token").asText(), "API_KEY_SCOPE").entrySet()) {
            for (String path : List.of("preview", "accept", "register")) {
                assertError(exchange(HttpMethod.POST, INVITATIONS + path, credential.getKey(), Map.of("token", token,
                        "username", "inv-never-" + shortId(), "password", PASSWORD)), HttpStatus.FORBIDDEN,
                        credential.getValue());
            }
        }
        assertThat(openInvitations(workspace, email)).isEqualTo(1);
        assertThat(memberships(workspace, restricted)).isZero();
    }

    @Test
    void acceptingNeedsASession() throws Exception {
        String token = inviteAndReadToken(email("anonymous"), "MEMBER");
        assertError(accept(token, null), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
    }

    @Test
    void anInvitationToTheDefaultWorkspaceIsAccepted() throws Exception {
        long manager = account("default-manager", email("default-manager"), true, null);
        join(DEFAULT_WORKSPACE_ID, manager, "ADMIN");
        String email = email("default-partner");
        long partner = account("default-partner", email, true, null);

        assertThat(invite(DEFAULT_WORKSPACE_ID, tokenForUser(manager), email, "MEMBER",
                projectRole(DEFAULT_PROJECT, "VIEWER")).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(accept(tokenFromMail(email), tokenForUser(partner)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(roleIn(DEFAULT_WORKSPACE_ID, partner)).isEqualTo("MEMBER");
        assertThat(owner.queryForObject("SELECT managed_by_workspace_id IS NULL FROM users WHERE id = ?", Boolean.class,
                partner)).as("an invited member is nobody's staff").isTrue();
    }

    @Test
    void projectsThatAreGoneAreSkipped() throws Exception {
        long gone = owner.queryForObject("INSERT INTO projects (workspace_id, slug, name) VALUES (?, ?, 'gone') RETURNING id",
                Long.class, workspace, "gone-" + shortId());
        String email = email("skips");
        long partner = account("skips", email, true, null);
        assertThat(invite(workspace, ownerToken, email, "MEMBER", List.of(Map.of("project_id", gone, "role", "EDITOR"),
                Map.of("project_id", project, "role", "VIEWER"))).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String token = tokenFromMail(email);
        owner.update("UPDATE projects SET deleted_at = now() WHERE id = ?", gone);

        assertThat(list(workspace, ownerToken).at("/0/project_roles")).as("only live projects are listed").hasSize(1);
        assertThat(accept(token, tokenForUser(partner)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(owner.queryForList("SELECT project_id FROM project_members WHERE user_id = ?", Long.class, partner))
                .containsExactly(project);
    }

    /* ── Tokens that no longer count ────────────────────────── */

    @Test
    void anExpiredInvitationIsRefusedAndReplacedByANewOne() throws Exception {
        String email = email("expired");
        long partner = account("expired", email, true, null);
        String expired = inviteAndReadToken(email, "MEMBER");
        long expiredId = list(workspace, ownerToken).at("/0/id").asLong();
        expire(expiredId);

        for (ResponseEntity<JsonNode> refused : everyUseOf(expired, partner)) {
            assertError(refused, HttpStatus.BAD_REQUEST, "TOKEN_EXPIRED");
        }
        assertThat(list(workspace, ownerToken).at("/0/status").asText()).isEqualTo("EXPIRED");

        String renewed = inviteAndReadToken(email, "ADMIN");
        JsonNode open = list(workspace, ownerToken);
        assertThat(open).hasSize(1);
        assertThat(open.at("/0/id").asLong()).isNotEqualTo(expiredId);
        assertThat(owner.queryForObject("SELECT revoked_at IS NOT NULL FROM workspace_invitations WHERE id = ?",
                Boolean.class, expiredId)).isTrue();
        assertError(accept(expired, tokenForUser(partner)), HttpStatus.BAD_REQUEST, "INVALID_TOKEN");
        assertThat(accept(renewed, tokenForUser(partner)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(roleIn(workspace, partner)).isEqualTo("ADMIN");
    }

    @Test
    void aRevokedInvitationIsRefused() throws Exception {
        String email = email("revoked");
        long partner = account("revoked", email, true, null);
        String token = inviteAndReadToken(email, "MEMBER");
        long id = list(workspace, ownerToken).at("/0/id").asLong();

        assertThat(revoke(workspace, id, ownerToken).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        ResponseEntity<JsonNode> unknown = accept("A".repeat(43), tokenForUser(partner));
        assertError(unknown, HttpStatus.BAD_REQUEST, "INVALID_TOKEN");
        for (ResponseEntity<JsonNode> refused : everyUseOf(token, partner)) {
            assertError(refused, HttpStatus.BAD_REQUEST, "INVALID_TOKEN");
            assertThat(refused.getBody().at("/error/message")).as("same answer as an unknown token")
                    .isEqualTo(unknown.getBody().at("/error/message"));
        }
        assertThat(list(workspace, ownerToken)).isEmpty();
        assertError(revoke(workspace, id, ownerToken), HttpStatus.NOT_FOUND, "INVITATION_NOT_FOUND");
        assertError(resend(workspace, id, ownerToken), HttpStatus.NOT_FOUND, "INVITATION_NOT_FOUND");
        // The address is free again.
        assertThat(invite(workspace, ownerToken, email, "MEMBER", List.of()).getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    @Test
    void anInvitationOfADeletedWorkspaceIsRefused() throws Exception {
        String email = email("deleted-ws");
        long partner = account("deleted-ws", email, true, null);
        String token = inviteAndReadToken(email, "MEMBER");
        owner.update("UPDATE workspaces SET deleted_at = now() WHERE id = ?", workspace);

        for (ResponseEntity<JsonNode> refused : everyUseOf(token, partner)) {
            assertError(refused, HttpStatus.BAD_REQUEST, "INVALID_TOKEN");
        }
    }

    @Test
    void resendingReplacesTheTokenAndStartsTheSevenDaysAgain() throws Exception {
        String email = email("resent");
        long partner = account("resent", email, true, null);
        String first = inviteAndReadToken(email, "MEMBER");
        long id = list(workspace, ownerToken).at("/0/id").asLong();
        expire(id);
        clearMailpit();

        ResponseEntity<JsonNode> resent = resend(workspace, id, ownerToken);

        assertThat(resent.getStatusCode()).as("%s", resent.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(resent.getBody().at("/data/status").asText()).isEqualTo("PENDING");
        assertThat(Instant.parse(resent.getBody().at("/data/expires_at").asText()))
                .isAfter(Instant.now().plus(Duration.ofDays(7)).minus(Duration.ofMinutes(5)));
        String second = tokenFromMail(email);
        assertThat(second).isNotEqualTo(first);
        assertThat(resent.getBody().toString()).doesNotContain(second);
        for (ResponseEntity<JsonNode> refused : everyUseOf(first, partner)) {
            assertError(refused, HttpStatus.BAD_REQUEST, "INVALID_TOKEN");
        }
        assertThat(accept(second, tokenForUser(partner)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertError(resend(workspace, id, ownerToken), HttpStatus.NOT_FOUND, "INVITATION_NOT_FOUND");
    }

    @Test
    void anInvitationCountsOnlyWhileItsInviterManagesTheWorkspace() throws Exception {
        long admin = account("admin", email("admin"), true, null);
        join(workspace, admin, "ADMIN");
        String email = email("way-back");
        long partner = account("way-back", email, true, null);
        assertThat(invite(workspace, tokenForUser(admin), email, "ADMIN", List.of()).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        String token = tokenFromMail(email);
        long id = list(workspace, ownerToken).at("/0/id").asLong();

        owner.update("UPDATE workspace_members SET role = 'MEMBER' WHERE workspace_id = ? AND user_id = ?", workspace, admin);
        for (ResponseEntity<JsonNode> refused : everyUseOf(token, partner)) {
            assertError(refused, HttpStatus.BAD_REQUEST, "INVALID_TOKEN");
        }
        owner.update("DELETE FROM workspace_members WHERE workspace_id = ? AND user_id = ?", workspace, admin);
        for (ResponseEntity<JsonNode> refused : everyUseOf(token, partner)) {
            assertError(refused, HttpStatus.BAD_REQUEST, "INVALID_TOKEN");
        }
        assertThat(list(workspace, ownerToken).at("/0/status").asText()).isEqualTo("INVITER_REMOVED");
        assertThat(memberships(workspace, partner)).isZero();

        // Another manager may take the invitation over by sending it again.
        clearMailpit();
        ResponseEntity<JsonNode> resent = resend(workspace, id, ownerToken);
        assertThat(resent.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resent.getBody().at("/data/invited_by").asText()).startsWith("inv-owner-");
        assertThat(resent.getBody().at("/data/status").asText()).isEqualTo("PENDING");
        assertThat(accept(tokenFromMail(email), tokenForUser(partner)).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /* ── Creating ───────────────────────────────────────────── */

    @Test
    void anAddressHasOneOpenInvitationPerWorkspace() {
        String email = email("twice");
        assertThat(invite(workspace, ownerToken, email, "MEMBER", List.of()).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertError(invite(workspace, ownerToken, email.toUpperCase(Locale.ROOT), "ADMIN", List.of()), HttpStatus.CONFLICT,
                "INVITATION_EXISTS");
        assertThat(openInvitations(workspace, email)).isEqualTo(1);
        // Another workspace may invite the same address.
        long second = provisionWorkspace(ownerId, "inv-second", WorkspaceType.COMPANY, "Second " + shortId()).workspaceId();
        assertThat(invite(second, ownerToken, email, "MEMBER", List.of()).getStatusCode()).isEqualTo(HttpStatus.CREATED);

        String memberEmail = email("member");
        long member = account("member", memberEmail, false, null);
        join(workspace, member, "MEMBER");
        assertError(invite(workspace, ownerToken, memberEmail, "ADMIN", List.of()), HttpStatus.CONFLICT, "ALREADY_MEMBER");
        assertThat(openInvitations(workspace, memberEmail)).isZero();
    }

    @Test
    void theManagerLearnsNothingAboutTheAccountOfAnAddress() {
        String verified = email("v");
        account("v", verified, true, null);
        String unverified = email("u");
        account("u", unverified, false, null);
        String managed = email("m");
        account("m", managed, true, company());

        for (String address : List.of(verified, unverified, managed, email("nobody"))) {
            ResponseEntity<JsonNode> created = invite(workspace, ownerToken, address, "MEMBER", List.of());
            assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(created.getBody().at("/data").propertyNames()).containsExactlyInAnyOrder("id", "email", "role",
                    "project_roles", "locale", "status", "invited_by", "created_at", "expires_at");
            assertThat(created.getBody().at("/data/status").asText()).isEqualTo("PENDING");
        }
    }

    @Test
    void invitationsAreValidatedLikeStaffAccounts() {
        String email = email("validated");
        assertError(invite(workspace, ownerToken, email, "OWNER", List.of()), HttpStatus.UNPROCESSABLE_CONTENT,
                "VALIDATION_FAILED");
        assertError(invite(workspace, ownerToken, "not-an-address", "MEMBER", List.of()), HttpStatus.UNPROCESSABLE_CONTENT,
                "VALIDATION_FAILED");
        assertError(invite(workspace, ownerToken, "victim@gmaİl.com", "MEMBER", List.of()), HttpStatus.BAD_REQUEST,
                "INVALID_EMAIL");
        List<Map<String, Object>> twice = new ArrayList<>(projectRole(project, "EDITOR"));
        twice.addAll(projectRole(project, "VIEWER"));
        assertError(invite(workspace, ownerToken, email, "MEMBER", twice), HttpStatus.BAD_REQUEST, "DUPLICATE_PROJECT");
        long foreignProject = projectOf(provisionWorkspace(ownerId, "inv-foreign", WorkspaceType.COMPANY,
                "Foreign " + shortId()).workspaceId());
        for (long unknown : List.of(foreignProject, 999_999_999L)) {
            assertError(invite(workspace, ownerToken, email, "MEMBER", projectRole(unknown, "VIEWER")),
                    HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND");
        }
        Map<String, Object> withLocale = new HashMap<>(Map.of("email", email, "role", "MEMBER", "locale", "fr"));
        assertError(exchange(HttpMethod.POST, invitations(workspace), ownerToken, withLocale), HttpStatus.BAD_REQUEST,
                "INVALID_LOCALE");
        assertThat(openInvitations(workspace, email)).isZero();
    }

    @Test
    void theMailIsInTheGivenLanguageOrTheInvitersOwn() throws Exception {
        String given = email("given");
        assertThat(exchange(HttpMethod.POST, invitations(workspace), ownerToken,
                Map.of("email", given, "role", "MEMBER", "locale", "tr")).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(awaitMessageFor(given, "davet").at("/Text").asText()).contains("davet etti");

        String inviters = email("inviters");
        assertThat(invite(workspace, ownerToken, inviters, "MEMBER", List.of()).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(awaitMessageFor(inviters, "Invitation to").at("/Text").asText()).contains("invited you to join");
    }

    /* ── Rights ─────────────────────────────────────────────── */

    @Test
    void onlyOwnersAndAdminsManageInvitationsAndStrangersFindNothing() throws Exception {
        long admin = account("mgr", email("mgr"), true, null);
        join(workspace, admin, "ADMIN");
        long member = account("mem", email("mem"), true, null);
        join(workspace, member, "MEMBER");
        long stranger = account("stranger", email("stranger"), true, null);
        long strangerWorkspace = provisionWorkspace(stranger, "stranger", WorkspaceType.COMPANY, "Other " + shortId())
                .workspaceId();
        String strangerToken = tokenForUser(stranger);

        String email = email("rights");
        ResponseEntity<JsonNode> created = invite(workspace, tokenForUser(admin), email, "ADMIN", List.of());
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = created.getBody().at("/data/id").asLong();

        for (Map.Entry<String, HttpStatus> caller : Map.of(tokenForUser(member), HttpStatus.FORBIDDEN, strangerToken,
                HttpStatus.NOT_FOUND).entrySet()) {
            String code = caller.getValue() == HttpStatus.FORBIDDEN ? "ACCESS_DENIED" : "WORKSPACE_NOT_FOUND";
            String token = caller.getKey();
            assertError(get(invitations(workspace), token), caller.getValue(), code);
            assertError(invite(workspace, token, email("nope"), "MEMBER", List.of()), caller.getValue(), code);
            assertError(resend(workspace, id, token), caller.getValue(), code);
            assertError(revoke(workspace, id, token), caller.getValue(), code);
        }
        // Through the stranger's own workspace the invitation is as unknown as any other id.
        assertError(resend(strangerWorkspace, id, strangerToken), HttpStatus.NOT_FOUND, "INVITATION_NOT_FOUND");
        assertError(revoke(strangerWorkspace, id, strangerToken), HttpStatus.NOT_FOUND, "INVITATION_NOT_FOUND");
        assertThat(list(strangerWorkspace, strangerToken)).isEmpty();
        assertThat(openInvitations(workspace, email)).isEqualTo(1);

        assertThat(resend(workspace, id, tokenForUser(admin)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(revoke(workspace, id, tokenForUser(admin)).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    /* ── Registering ────────────────────────────────────────── */

    @Test
    void somebodyWithoutAnAccountRegistersThroughTheInvitationWhilePublicRegistrationIsOff() throws Exception {
        assertThat(get("/api/v1/auth/config", null).getBody().at("/data/registration_enabled").asBoolean()).isFalse();
        String email = email("newcomer");
        assertThat(invite(workspace, ownerToken, email, "MEMBER", projectRole(project, "VIEWER")).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        String token = tokenFromMail(email);
        assertThat(preview(token).getBody().at("/data/account_exists").asBoolean()).isFalse();
        String username = "inv-new-" + shortId();

        ResponseEntity<JsonNode> registered = register(token, username, PASSWORD);

        assertThat(registered.getStatusCode()).as("%s", registered.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(registered.getBody().at("/data/must_change_password").asBoolean()).isFalse();
        long id = trackUser(username);
        assertThat(owner.queryForMap("""
                SELECT email, role, platform_admin, must_change_password, managed_by_workspace_id, locale,
                       activated_at IS NOT NULL AS active, email_verified_at IS NOT NULL AS verified
                  FROM users WHERE id = ?""", id))
                .containsEntry("email", email).containsEntry("role", "VIEWER").containsEntry("platform_admin", false)
                .containsEntry("must_change_password", false).containsEntry("managed_by_workspace_id", null)
                .containsEntry("active", true).containsEntry("verified", true).containsEntry("locale", "en");
        // Signed in like after verify-email: access token and refresh cookie; only the inviting workspace.
        JsonNode workspaces = get("/api/v1/workspaces", registered.getBody().at("/data/token").asText()).getBody().at("/data");
        assertThat(workspaces).hasSize(1);
        assertThat(workspaces.at("/0/id").asLong()).isEqualTo(workspace);
        assertThat(workspaces.at("/0/projects/0/role").asText()).isEqualTo("VIEWER");
        assertThat(registered.getHeaders().getFirst(HttpHeaders.SET_COOKIE)).contains("HttpOnly");
        assertThat(postRefresh(extractRefreshCookie(registered)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(login(email, PASSWORD).getStatusCode()).isEqualTo(HttpStatus.OK);

        String second = "inv-second-" + shortId();
        assertError(register(token, second, PASSWORD), HttpStatus.BAD_REQUEST, "INVALID_TOKEN");
        assertThat(usersNamed(second)).isZero();
    }

    @Test
    void registeringNeverTakesOverAnActivatedAccount() throws Exception {
        String verifiedEmail = email("taken");
        long verified = account("taken", verifiedEmail, true, null);
        String unverifiedEmail = email("unconfirmed");
        long unverified = account("unconfirmed", unverifiedEmail, false, null);

        for (Map.Entry<Long, String> holder : Map.of(verified, verifiedEmail, unverified, unverifiedEmail).entrySet()) {
            String token = inviteAndReadToken(holder.getValue(), "ADMIN");
            Map<String, Object> before = owner.queryForMap("SELECT * FROM users WHERE id = ?", holder.getKey());
            String username = "inv-thief-" + shortId();

            assertThat(preview(token).getBody().at("/data/account_exists").asBoolean()).isTrue();
            assertError(register(token, username, PASSWORD), HttpStatus.CONFLICT, "EMAIL_TAKEN");

            assertThat(owner.queryForMap("SELECT * FROM users WHERE id = ?", holder.getKey())).isEqualTo(before);
            assertThat(memberships(workspace, holder.getKey())).isZero();
            assertThat(usersNamed(username)).isZero();
            assertThat(openInvitations(workspace, holder.getValue())).as("the invitation stays open").isEqualTo(1);
        }
    }

    @Test
    void aNeverConfirmedRegistrationGivesWayEvenWithTheSameUsername() throws Exception {
        String email = email("pending");
        String username = "inv-pending-" + shortId();
        long pending = owner.queryForObject("INSERT INTO users (username, email, password, role, created_at) "
                + "VALUES (?, ?, 'somebody-elses-hash', 'VIEWER', now()) RETURNING id", Long.class, username, email);
        createdUsers.add(pending);
        String token = inviteAndReadToken(email, "MEMBER");
        assertThat(preview(token).getBody().at("/data/account_exists").asBoolean()).isFalse();

        assertThat(register(token, username, PASSWORD).getStatusCode()).isEqualTo(HttpStatus.OK);

        long registered = trackUser(username);
        assertThat(registered).isNotEqualTo(pending);
        assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE id = ?", Long.class, pending)).isZero();
        assertThat(login(username, PASSWORD).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void theNameAndThePasswordFollowTheRulesOfRegistrationAndAFailureKeepsTheToken() throws Exception {
        String taken = "inv-held-" + shortId();
        createActivatedUser(taken, null, PASSWORD, null, null, false);
        String token = inviteAndReadToken(email("rules"), "MEMBER");

        assertError(register(token, taken, PASSWORD), HttpStatus.CONFLICT, "USERNAME_TAKEN");
        assertError(register(token, "admin", PASSWORD), HttpStatus.BAD_REQUEST, "RESERVED_USERNAME");
        assertError(register(token, "a@b.c", PASSWORD), HttpStatus.BAD_REQUEST, "INVALID_USERNAME");
        assertError(register(token, "inv-ok-" + shortId(), "short"), HttpStatus.BAD_REQUEST, "PASSWORD_TOO_SHORT");
        assertError(register(token, "inv-ok-" + shortId(), "ş".repeat(40)), HttpStatus.BAD_REQUEST, "PASSWORD_TOO_LONG");
        assertError(exchange(HttpMethod.POST, INVITATIONS + "register", null, Map.of("token", token, "username",
                "inv-ok-" + shortId(), "password", PASSWORD, "locale", "fr")), HttpStatus.BAD_REQUEST, "INVALID_LOCALE");

        String username = "inv-ok-" + shortId();
        assertThat(register(token, username, PASSWORD).getStatusCode()).isEqualTo(HttpStatus.OK);
        trackUser(username);
    }

    /* ── Limits (P11 / 22) ──────────────────────────────────── */

    @Test
    void aFullWorkspaceInvitesNobodyAndUsesUpNoMailBudget() throws Exception {
        authProperties.setInvitationRateLimitPerDayPerEmail(1);
        String waiting = email("waiting");
        long expired = invite(workspace, ownerToken, waiting, "MEMBER", List.of()).getBody().at("/data/id").asLong();
        expire(expired);
        String address = email("full");
        try {
            memberLimit(1); // the owner
            assertError(invite(workspace, ownerToken, address, "MEMBER", List.of()), HttpStatus.CONFLICT, "QUOTA_EXCEEDED");
            authProperties.setInvitationRateLimitPerDayPerEmail(2);
            assertError(resend(workspace, expired, ownerToken), HttpStatus.CONFLICT, "QUOTA_EXCEEDED");
            assertThat(openInvitations(workspace, address)).isZero();

            // Neither refusal counted: there is still exactly one mail left for each address.
            memberLimit(3);
            assertThat(resend(workspace, expired, ownerToken).getStatusCode()).isEqualTo(HttpStatus.OK);
            authProperties.setInvitationRateLimitPerDayPerEmail(1);
            assertThat(invite(workspace, ownerToken, address, "MEMBER", List.of()).getStatusCode())
                    .isEqualTo(HttpStatus.CREATED);
        } finally {
            memberLimit(50);
        }
    }

    @Test
    void registeringForAFullWorkspaceLeavesNoAccountBehind() throws Exception {
        String token = inviteAndReadToken(email("late"), "MEMBER");
        String username = "inv-late-" + shortId();
        try {
            memberLimit(1);
            assertError(register(token, username, PASSWORD), HttpStatus.CONFLICT, "QUOTA_EXCEEDED");
            assertThat(usersNamed(username)).isZero();
        } finally {
            memberLimit(50);
        }
        assertThat(register(token, username, PASSWORD).getStatusCode()).isEqualTo(HttpStatus.OK);
        trackUser(username);
    }

    @Test
    void twoPeopleAcceptingForTheLastFreePlaceGiveOneMember() throws Exception {
        String firstAddress = email("last-a");
        String secondAddress = email("last-b");
        String firstToken = inviteAndReadToken(firstAddress, "MEMBER");
        String secondToken = inviteAndReadToken(secondAddress, "MEMBER");
        String first = tokenForUser(account("last-a", firstAddress, true, null));
        String second = tokenForUser(account("last-b", secondAddress, true, null));
        try {
            memberLimit(2);
            List<ResponseEntity<JsonNode>> answers = race(() -> accept(firstToken, first), () -> accept(secondToken, second));

            assertThat(answers).extracting(answer -> answer.getStatusCode().value()).containsExactlyInAnyOrder(200, 409);
            answers.stream().filter(answer -> answer.getStatusCode().value() == 409)
                    .forEach(answer -> assertError(answer, HttpStatus.CONFLICT, "QUOTA_EXCEEDED"));
        } finally {
            memberLimit(50);
        }
    }

    /** The members a company workspace may have; 50 is the default of V46. */
    private static void memberLimit(int members) {
        ownerJdbc().update("UPDATE system_settings SET quota_company_members = ?", members);
    }

    /* ── Races ──────────────────────────────────────────────── */

    @Test
    void twoConcurrentAcceptsMakeExactlyOneMembership() throws Exception {
        String email = email("double");
        long partner = account("double", email, true, null);
        String token = inviteAndReadToken(email, "MEMBER", projectRole(project, "EDITOR"));
        String session = tokenForUser(partner);

        List<ResponseEntity<JsonNode>> answers = race(() -> accept(token, session), () -> accept(token, session));

        assertThat(answers).allSatisfy(answer -> assertThat(answer.getStatusCode()).isEqualTo(HttpStatus.OK));
        assertThat(memberships(workspace, partner)).isEqualTo(1);
        assertThat(owner.queryForObject("SELECT count(*) FROM project_members WHERE user_id = ?", Long.class, partner))
                .isEqualTo(1);
    }

    @Test
    void twoConcurrentRegistrationsMakeExactlyOneAccount() throws Exception {
        String email = email("double-reg");
        String token = inviteAndReadToken(email, "MEMBER");
        String one = "inv-one-" + shortId();
        String two = "inv-two-" + shortId();

        List<ResponseEntity<JsonNode>> answers = race(() -> register(token, one, PASSWORD), () -> register(token, two, PASSWORD));

        owner.queryForList("SELECT id FROM users WHERE username IN (?, ?)", Long.class, one, two).forEach(createdUsers::add);
        assertThat(answers).filteredOn(answer -> answer.getStatusCode() == HttpStatus.OK).hasSize(1);
        assertThat(answers).filteredOn(answer -> answer.getStatusCode() != HttpStatus.OK)
                .singleElement().satisfies(answer -> assertError(answer, HttpStatus.BAD_REQUEST, "INVALID_TOKEN"));
        assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE email = ?", Long.class, email)).isEqualTo(1);
        assertThat(owner.queryForObject("SELECT count(*) FROM workspace_members WHERE workspace_id = ?", Long.class,
                workspace)).as("the owner and one newcomer").isEqualTo(2);
    }

    @Test
    void twoConcurrentInvitationsOfOneAddressMakeOne() throws Exception {
        String email = email("race");

        List<ResponseEntity<JsonNode>> answers = race(() -> invite(workspace, ownerToken, email, "MEMBER", List.of()),
                () -> invite(workspace, ownerToken, email, "ADMIN", List.of()));

        assertThat(answers).extracting(ResponseEntity::getStatusCode)
                .containsExactlyInAnyOrder(HttpStatus.CREATED, HttpStatus.CONFLICT);
        assertThat(answers).filteredOn(answer -> answer.getStatusCode() == HttpStatus.CONFLICT)
                .singleElement().satisfies(answer -> assertError(answer, HttpStatus.CONFLICT, "INVITATION_EXISTS"));
        assertThat(openInvitations(workspace, email)).isEqualTo(1);
    }

    @Test
    void acceptingAndRevokingTakeTurns() throws Exception {
        for (int round = 0; round < 6; round++) {
            String email = email("turns" + round);
            long partner = account("turns" + round, email, true, null);
            String token = inviteAndReadToken(email, "MEMBER");
            long id = owner.queryForObject("SELECT id FROM workspace_invitations WHERE email = ?", Long.class, email);
            String session = tokenForUser(partner);

            List<ResponseEntity<JsonNode>> answers = race(() -> accept(token, session), () -> revoke(workspace, id, ownerToken));

            if (answers.getFirst().getStatusCode() == HttpStatus.OK) {
                assertError(answers.getLast(), HttpStatus.NOT_FOUND, "INVITATION_NOT_FOUND");
                assertThat(memberships(workspace, partner)).isEqualTo(1);
            } else {
                assertError(answers.getFirst(), HttpStatus.BAD_REQUEST, "INVALID_TOKEN");
                assertThat(answers.getLast().getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
                assertThat(memberships(workspace, partner)).isZero();
            }
        }
    }

    /** The invitation refers to its inviter's account, which the deletion has locked: they must not deadlock. */
    @Test
    void invitingAndDeletingTheInviterDoNotBlockEachOther() throws Exception {
        for (int round = 0; round < 6; round++) {
            long admin = account("leaver" + round, email("leaver" + round), true, null);
            join(workspace, admin, "ADMIN");
            String session = tokenForUser(admin);
            String email = email("by-leaver" + round);

            List<ResponseEntity<JsonNode>> answers = race(() -> invite(workspace, session, email, "MEMBER", List.of()),
                    () -> exchange(HttpMethod.POST, "/api/v1/account/delete", session, Map.of("password", PASSWORD)));

            assertThat(answers.getLast().getStatusCode()).as("%s", answers.getLast().getBody()).isEqualTo(HttpStatus.NO_CONTENT);
            if (answers.getFirst().getStatusCode() != HttpStatus.CREATED) {
                assertError(answers.getFirst(), HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND");
            }
        }
        assertThat(list(workspace, ownerToken)).allSatisfy(invitation -> {
            assertThat(invitation.at("/status").asText()).isEqualTo("INVITER_REMOVED");
            assertThat(invitation.at("/invited_by").isNull()).as("a deleted inviter is not named").isTrue();
        });
    }

    /** Whatever changes while a request waits for the workspace counts: everything is read again under its lock. */
    @Test
    void theRulesAreCheckedAgainUnderTheWorkspaceLock() throws Exception {
        long admin = account("waiting-admin", email("waiting-admin"), true, null);
        join(workspace, admin, "ADMIN");
        String adminSession = tokenForUser(admin);
        Map<String, String> changes = Map.of(
                "revoked", "UPDATE workspace_invitations SET revoked_at = now() WHERE workspace_id = %d AND revoked_at IS NULL",
                "replaced", "UPDATE workspace_invitations SET token_hash = 'x' || id WHERE workspace_id = %d",
                "demoted", "UPDATE workspace_members SET role = 'MEMBER' WHERE workspace_id = %d AND user_id = " + admin,
                "deleted", "UPDATE workspaces SET deleted_at = now() WHERE id = %d");
        for (Map.Entry<String, String> change : changes.entrySet()) {
            for (boolean registers : List.of(false, true)) {
                String email = email("w-" + change.getKey());
                String username = "inv-waits-" + shortId();
                String session = registers ? null : tokenForUser(account("waits", email, true, null));
                clearMailpit();
                assertThat(invite(workspace, adminSession, email, "MEMBER", List.of()).getStatusCode())
                        .isEqualTo(HttpStatus.CREATED);
                String token = tokenFromMail(email);

                ResponseEntity<JsonNode> answer = changeWhileItWaits(String.format(change.getValue(), workspace),
                        () -> registers ? register(token, username, PASSWORD) : accept(token, session));

                assertError(answer, HttpStatus.BAD_REQUEST, "INVALID_TOKEN");
                assertThat(usersNamed(username)).isZero();
                assertThat(owner.queryForObject("SELECT count(*) FROM workspace_members WHERE workspace_id = ?", Long.class,
                        workspace)).as("owner and admin, after %s", change.getKey()).isEqualTo(2);
                owner.update("UPDATE workspaces SET deleted_at = NULL WHERE id = ?", workspace);
                owner.update("UPDATE workspace_members SET role = 'ADMIN' WHERE workspace_id = ? AND user_id = ?",
                        workspace, admin);
            }
        }

        String email = email("w-create");
        assertError(changeWhileItWaits(String.format(changes.get("demoted"), workspace),
                () -> invite(workspace, adminSession, email, "MEMBER", List.of())), HttpStatus.FORBIDDEN, "ACCESS_DENIED");
        assertThat(openInvitations(workspace, email)).isZero();
    }

    /**
     * An invitation refers to its inviter while the workspace is locked, and others wait for that workspace
     * holding the inviter's row ({@code findByIdForUpdate}). The two lock modes must not conflict.
     */
    @Test
    void anAccountThatIsBeingChangedCanStillInvite() throws Exception {
        ResponseEntity<JsonNode> created = transactionTemplate.execute(status -> {
            users.findByIdForUpdate(ownerId).orElseThrow();
            try {
                return CompletableFuture.supplyAsync(
                        () -> invite(workspace, ownerToken, email("meanwhile"), "MEMBER", List.of())).get(20, TimeUnit.SECONDS);
            } catch (Exception ex) {
                throw new IllegalStateException("The invitation waited for the account", ex);
            }
        });
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    /**
     * Four parties, three of them strangers to each other: somebody's request (R) is purging expired
     * registrations and goes on to lock the active account A; A (C) accepts into the workspace in which T
     * makes an account. T must not wait for R's purge while it holds the workspace, or R waits for C, C for
     * T and T for R. A second expired registration, held by the test, stops R in the middle of its purge.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void makingAnAccountDoesNotDeadlockWithAPurgeAndAnAcceptance(boolean staff) throws Exception {
        authProperties.setRegistrationEnabled(true);
        String activeEmail = email("cycle-active");
        String session = tokenForUser(account("cycle-active", activeEmail, true, null));
        String acceptToken = inviteAndReadToken(activeEmail, "MEMBER");
        String registerToken = inviteAndReadToken(email("cycle-new"), "MEMBER");
        String username = "inv-cycle-" + shortId();
        long purged = expiredRegistration(72);
        long held = expiredRegistration(60);

        try (Connection holder = owner.getDataSource().getConnection(); Statement sql = holder.createStatement()) {
            holder.setAutoCommit(false);
            sql.execute("SELECT 1 FROM users WHERE id = " + held + " FOR UPDATE");
            CompletableFuture<ResponseEntity<JsonNode>> purging = CompletableFuture.supplyAsync(() -> exchange(
                    HttpMethod.POST, "/api/v1/auth/resend-verification", null, Map.of("email", activeEmail)));
            awaitWaiting(1, purging);
            assertThat(owner.queryForList("SELECT id FROM users WHERE id = ? FOR UPDATE SKIP LOCKED", Long.class, purged))
                    .as("the purge holds the first registration").isEmpty();
            CompletableFuture<ResponseEntity<JsonNode>> making = CompletableFuture.supplyAsync(() -> staff
                    ? exchange(HttpMethod.POST, "/api/v1/workspaces/" + workspace + "/staff", ownerToken,
                            Map.of("username", username, "role", "MEMBER", "temporary_password", PASSWORD))
                    : register(registerToken, username, PASSWORD));
            awaitWaiting(2, making);
            CompletableFuture<ResponseEntity<JsonNode>> accepting =
                    CompletableFuture.supplyAsync(() -> accept(acceptToken, session));
            awaitWaitingOrDone(3, accepting);
            holder.rollback();

            assertThat(accepting.get(30, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(making.get(30, TimeUnit.SECONDS).getStatusCode())
                    .isEqualTo(staff ? HttpStatus.CREATED : HttpStatus.OK);
            assertThat(purging.get(30, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        }
        trackUser(username);
    }

    /**
     * The invitation refers to its inviter, so its request holds the workspace and waits for the inviter's
     * row while the inviter confirms an e-mail change ({@code FOR UPDATE}). That confirmation waits for the
     * registration of the new address; whoever purges it must not go on to wait for an account that waits
     * for the workspace.
     */
    @Test
    void invitingWaitsForTheEmailChangeOfTheInviterWithoutADeadlock() throws Exception {
        authProperties.setRegistrationEnabled(true);
        String partnerEmail = email("chain-partner");
        String partnerSession = tokenForUser(account("chain-partner", partnerEmail, true, null));
        String acceptToken = inviteAndReadToken(partnerEmail, "MEMBER");
        String ownerName = owner.queryForObject("SELECT username FROM users WHERE id = ?", String.class, ownerId);
        String newAddress = email("chain-new");
        assertThat(exchange(HttpMethod.PUT, "/api/v1/auth/profile", ownerToken, Map.of("username", ownerName,
                "email", newAddress, "current_password", PASSWORD)).getStatusCode()).isEqualTo(HttpStatus.OK);
        String changeToken = extractToken(EMAIL_CHANGE_LINK,
                awaitMessageFor(newAddress, "Confirm your new e-mail address").at("/HTML").asText());

        long expired = expiredRegistration(72);
        owner.update("UPDATE users SET email = ? WHERE id = ?", newAddress, expired);
        whilePurging(expired, () -> exchange(HttpMethod.POST, "/api/v1/auth/resend-verification", null,
                Map.of("email", partnerEmail)), HttpStatus.ACCEPTED, List.of(
                new Waiting(() -> exchange(HttpMethod.POST, "/api/v1/auth/email/change/confirm", null,
                        Map.of("token", changeToken)), HttpStatus.OK),
                new Waiting(() -> invite(workspace, ownerToken, email("chain-invited"), "MEMBER", List.of()), HttpStatus.CREATED),
                new Waiting(() -> accept(acceptToken, partnerSession), HttpStatus.OK)));

        assertThat(owner.queryForObject("SELECT email FROM users WHERE id = ?", String.class, ownerId)).isEqualTo(newAddress);
    }

    /** Rows it has deleted but not committed would be in the way of others who hold what the workspace waits for. */
    @Test
    void makingAnAccountHoldsNoRegistrationsWhileItWaitsForTheWorkspace() throws Exception {
        String token = inviteAndReadToken(email("holds-nothing"), "MEMBER");
        String username = "inv-holds-" + shortId();
        long expired = expiredRegistration(72);

        ResponseEntity<JsonNode> answer = whileItWaits(sql ->
                assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE id = ?", Long.class, expired))
                        .as("the purge is committed already").isZero(),
                () -> register(token, username, PASSWORD));

        assertThat(answer.getStatusCode()).isEqualTo(HttpStatus.OK);
        trackUser(username);
    }

    /** Somebody else is busy with the never-confirmed registration of the address: no waiting under the workspace's lock. */
    @Test
    void makingAnAccountDoesNotWaitForTheRegistrationItReplaces() throws Exception {
        String email = email("busy-pending");
        String token = inviteAndReadToken(email, "MEMBER");
        long pending = owner.queryForObject("INSERT INTO users (username, email, password, role, created_at) "
                + "VALUES (?, ?, 'hash', 'VIEWER', now()) RETURNING id", Long.class, "inv-busy-" + shortId(), email);
        createdUsers.add(pending);
        String username = "inv-replaces-" + shortId();

        try (Connection holder = owner.getDataSource().getConnection(); Statement sql = holder.createStatement()) {
            holder.setAutoCommit(false);
            sql.execute("SELECT 1 FROM users WHERE id = " + pending + " FOR UPDATE");
            assertError(CompletableFuture.supplyAsync(() -> register(token, username, PASSWORD)).get(15, TimeUnit.SECONDS),
                    HttpStatus.CONFLICT, "CONCURRENT_CHANGE");
            holder.rollback();
        }
        assertThat(register(token, username, PASSWORD).getStatusCode()).isEqualTo(HttpStatus.OK);
        trackUser(username);
    }

    /* ── The platform's role bridge ─────────────────────────── */

    /** Otherwise the admins of the default workspace could reset the password and act in the inviting workspace. */
    @Test
    void aPlatformRoleDoesNotHandAnInvitedAccountToTheDefaultWorkspace() throws Exception {
        String email = email("bridged");
        String username = "inv-bridged-" + shortId();
        assertThat(register(inviteAndReadToken(email, "ADMIN"), username, PASSWORD).getStatusCode()).isEqualTo(HttpStatus.OK);
        long invited = trackUser(username);
        long defaultAdmin = account("default-admin", email("default-admin"), true, null);
        join(DEFAULT_WORKSPACE_ID, defaultAdmin, "ADMIN");

        changeRole(invited, "EDITOR");

        assertThat(managedBy(invited)).isNull();
        assertThat(roleIn(DEFAULT_WORKSPACE_ID, invited)).as("the bridge still gives the role").isEqualTo("MEMBER");
        assertError(resetPassword(invited, defaultAdmin), HttpStatus.FORBIDDEN, "NOT_MANAGED");
        assertThat(login(username, PASSWORD).getStatusCode()).isEqualTo(HttpStatus.OK);

        // It stays the person's own after they have left the workspace that invited them.
        owner.update("DELETE FROM workspace_members WHERE workspace_id = ? AND user_id = ?", workspace, invited);
        changeRole(invited, "VIEWER");
        assertThat(managedBy(invited)).isNull();
    }

    @Test
    void anInvitedUserStaysUnmanagedAndCanAcceptNewInvitationsAfterTheInvitingWorkspaceIsPurged() throws Exception {
        String email = email("purged-ws");
        String username = "inv-purged-" + shortId();
        assertThat(register(inviteAndReadToken(email, "MEMBER", projectRole(project, "VIEWER")), username, PASSWORD)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        long invited = trackUser(username);
        assertThat(owner.queryForObject("SELECT joined_by_invitation FROM users WHERE id = ?", Boolean.class, invited))
                .isTrue();

        // Owner soft-deletes the inviting company workspace, and WorkspacePurgeJob permanently purges it
        // (removing all workspace_invitations rows of that workspace).
        String wsName = owner.queryForObject("SELECT name FROM workspaces WHERE id = ?", String.class, workspace);
        String deletePath = "/api/v1/workspaces/" + workspace + "?confirm_name="
                + java.net.URLEncoder.encode(wsName, java.nio.charset.StandardCharsets.UTF_8);
        assertThat(exchange(HttpMethod.DELETE, deletePath, ownerToken, null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        owner.update("UPDATE workspaces SET deleted_at = now() - interval '31 days', "
                + "purge_after = now() - interval '1 day' WHERE id = ?", workspace);

        WorkspacePurgeJob.PurgeSummary summary = workspacePurgeJob.runPurge();
        assertThat(summary.workspacesPurged()).isGreaterThanOrEqualTo(1);
        assertThat(summary.failures()).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM workspaces WHERE id = ?", Long.class, workspace)).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM workspace_invitations WHERE accepted_by = ?",
                Long.class, invited)).isZero();
        assertThat(owner.queryForObject("SELECT joined_by_invitation FROM users WHERE id = ?", Boolean.class, invited))
                .isTrue();

        // A platform role change must still leave the account unmanaged by the default workspace.
        changeRole(invited, "EDITOR");
        assertThat(managedBy(invited)).isNull();
        long defaultAdmin = account("default-admin-purged", email("default-admin-purged"), true, null);
        join(DEFAULT_WORKSPACE_ID, defaultAdmin, "ADMIN");
        assertError(resetPassword(invited, defaultAdmin), HttpStatus.FORBIDDEN, "NOT_MANAGED");

        // The account is NOT blocked by 409 ACCOUNT_MANAGED and can accept an invitation to another company.
        long otherCompany = provisionWorkspace(ownerId, "inv-other", WorkspaceType.COMPANY, "Other " + shortId())
                .workspaceId();
        clearMailpit();
        assertThat(invite(otherCompany, ownerToken, email, "MEMBER", List.of()).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        assertThat(accept(tokenFromMail(email), tokenForUser(invited)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(roleIn(otherCompany, invited)).isEqualTo("MEMBER");
    }

    @Test
    void aMemberOfAnotherLiveWorkspaceStaysUnmanagedAndAPlatformAccountStaysManaged() {
        long member = account("other-member", email("other-member"), true, null);
        join(workspace, member, "MEMBER");
        changeRole(member, "EDITOR");
        assertThat(managedBy(member)).isNull();

        String name = "inv-platform-" + shortId();
        assertThat(exchange(HttpMethod.POST, "/api/v1/platform/users", adminToken(),
                Map.of("username", name, "role", "VIEWER", "password", PASSWORD)).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long made = trackUser(name);
        for (String role : List.of("EDITOR", "ADMIN", "VIEWER")) {
            changeRole(made, role);
            assertThat(managedBy(made)).as(role).isEqualTo("ADMIN".equals(role) ? null : DEFAULT_WORKSPACE_ID);
        }
        long defaultAdmin = account("default-boss", email("default-boss"), true, null);
        join(DEFAULT_WORKSPACE_ID, defaultAdmin, "ADMIN");
        assertThat(resetPassword(made, defaultAdmin).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    /** Both lock the account's row, so whichever comes second sees what the first one did. */
    @Test
    void acceptingAndAPlatformRoleChangeTakeTurns() throws Exception {
        String first = email("accepts-first");
        long accepts = account("accepts-first", first, true, null);
        String token = inviteAndReadToken(first, "ADMIN");
        String session = tokenForUser(accepts);
        String admin = adminToken();
        CompletableFuture<ResponseEntity<JsonNode>> roleChange = new CompletableFuture<>();
        ResponseEntity<JsonNode> accepted = whileItWaits(sql -> {
            CompletableFuture.supplyAsync(() -> roleChange(accepts, "EDITOR", admin)).thenAccept(roleChange::complete);
            awaitWaiting(2, roleChange);
        }, () -> accept(token, session));
        assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(roleChange.get(30, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(managedBy(accepts)).isNull();

        // The other way round: the bridge is stopped at the membership row it changes, holding the account.
        String second = email("bridged-first");
        long bridged = account("bridged-first", second, true, null);
        join(DEFAULT_WORKSPACE_ID, bridged, "MEMBER");
        String late = inviteAndReadToken(second, "ADMIN");
        String lateSession = tokenForUser(bridged);
        try (Connection holder = owner.getDataSource().getConnection(); Statement sql = holder.createStatement()) {
            holder.setAutoCommit(false);
            sql.execute("SELECT 1 FROM workspace_members WHERE workspace_id = 1 AND user_id = " + bridged + " FOR UPDATE");
            CompletableFuture<ResponseEntity<JsonNode>> changing =
                    CompletableFuture.supplyAsync(() -> roleChange(bridged, "EDITOR", admin));
            awaitWaiting(1, changing);
            CompletableFuture<ResponseEntity<JsonNode>> accepting =
                    CompletableFuture.supplyAsync(() -> accept(late, lateSession));
            awaitWaiting(2, accepting);
            holder.rollback();
            assertThat(changing.get(30, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertError(accepting.get(30, TimeUnit.SECONDS), HttpStatus.CONFLICT, "ACCOUNT_MANAGED");
        }
        assertThat(memberships(workspace, bridged)).isZero();
    }

    /* ── Deleting an account ────────────────────────────────── */

    @Test
    void deletingAnAccountRemovesTheAcceptedInvitationsThatHoldItsAddress() throws Exception {
        String email = email("forgotten");
        long partner = account("forgotten", email, true, null);
        String session = tokenForUser(partner);
        assertThat(accept(inviteAndReadToken(email, "MEMBER"), session).getStatusCode()).isEqualTo(HttpStatus.OK);
        String stays = email("stays");
        assertThat(invite(workspace, ownerToken, stays, "MEMBER", List.of()).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(owner.queryForObject("SELECT count(*) FROM workspace_invitations WHERE email = ?", Long.class, email))
                .isEqualTo(1);

        assertThat(exchange(HttpMethod.POST, "/api/v1/account/delete", session, Map.of("password", PASSWORD)).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);

        assertThat(owner.queryForObject("SELECT count(*) FROM workspace_invitations WHERE email = ?", Long.class, email))
                .isZero();
        assertThat(openInvitations(workspace, stays)).isEqualTo(1);
    }

    /** Rows of accounts and workspaces are removed by the purge and by clean-ups: no invitation may hold them. */
    @Test
    void invitationsNeverBlockTheRemovalOfAnAccountOrAWorkspace() throws Exception {
        long admin = account("gone-admin", email("gone-admin"), true, null);
        join(workspace, admin, "ADMIN");
        String email = email("gone");
        long partner = account("gone", email, true, null);
        assertThat(invite(workspace, tokenForUser(admin), email, "MEMBER", List.of()).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        assertThat(accept(tokenFromMail(email), tokenForUser(partner)).getStatusCode()).isEqualTo(HttpStatus.OK);
        String open = email("open");
        assertThat(invite(workspace, tokenForUser(admin), open, "MEMBER", List.of()).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);

        owner.update("DELETE FROM users WHERE id = ?", admin);
        assertThat(openInvitations(workspace, open)).isEqualTo(1);
        owner.update("DELETE FROM users WHERE id = ?", partner);
        assertThat(owner.queryForObject("SELECT count(*) FROM workspace_invitations WHERE email = ?", Long.class, email))
                .isZero();
        owner.update("DELETE FROM workspaces WHERE id = ?", workspace);
        assertThat(owner.queryForObject("SELECT count(*) FROM workspace_invitations WHERE workspace_id = ?", Long.class,
                workspace)).isZero();
    }

    /* ── Rate limits ────────────────────────────────────────── */

    @Test
    void createsAndResendsShareTheDailyBudgetOfTheWorkspace() {
        assertThat(originalPerWorkspace).isEqualTo(50);
        authProperties.setInvitationRateLimitPerDayPerWorkspace(2);
        long member = account("budget", email("budget"), true, null);
        join(workspace, member, "MEMBER");
        long stranger = account("budget-x", email("budget-x"), true, null);
        for (long caller : List.of(member, stranger, member)) {
            assertThat(invite(workspace, tokenForUser(caller), email("x"), "MEMBER", List.of()).getStatusCode())
                    .as("no budget is spent by somebody who manages nothing").isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        }

        ResponseEntity<JsonNode> created = invite(workspace, ownerToken, email("b1"), "MEMBER", List.of());
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = created.getBody().at("/data/id").asLong();
        assertThat(resend(workspace, id, ownerToken).getStatusCode()).isEqualTo(HttpStatus.OK);

        for (ResponseEntity<JsonNode> refused : List.of(resend(workspace, id, ownerToken),
                invite(workspace, ownerToken, email("b2"), "MEMBER", List.of()))) {
            assertError(refused, HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED");
            assertThat(Long.parseLong(refused.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)))
                    .isBetween(3_600L, 86_400L);
        }
        // Another workspace has a budget of its own.
        long second = provisionWorkspace(ownerId, "inv-budget", WorkspaceType.COMPANY, "Budget " + shortId()).workspaceId();
        assertThat(invite(second, ownerToken, email("b3"), "MEMBER", List.of()).getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    @Test
    void anAddressIsMailedOnlySoOftenAcrossWorkspacesWithoutSpendingItsOwnMailQuota() {
        assertThat(originalPerEmail).isEqualTo(5);
        authProperties.setInvitationRateLimitPerDayPerEmail(2);
        String email = email("busy");
        account("busy", email, true, null);
        long second = provisionWorkspace(ownerId, "inv-busy", WorkspaceType.COMPANY, "Busy " + shortId()).workspaceId();
        long third = provisionWorkspace(ownerId, "inv-busy3", WorkspaceType.COMPANY, "Busy3 " + shortId()).workspaceId();

        assertThat(invite(workspace, ownerToken, email, "MEMBER", List.of()).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(invite(second, ownerToken, email, "MEMBER", List.of()).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertError(invite(third, ownerToken, email, "MEMBER", List.of()), HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED");

        // The address can still use all of its own reset mails (3 per hour).
        for (int i = 0; i < authProperties.getMailRateLimitPerHourPerEmail(); i++) {
            assertThat(exchange(HttpMethod.POST, "/api/v1/auth/forgot-password", null, Map.of("email", email)).getStatusCode())
                    .isEqualTo(HttpStatus.ACCEPTED);
        }
    }

    @Test
    void anAddressOverItsLimitDoesNotSpendTheBudgetOfTheWorkspace() {
        authProperties.setInvitationRateLimitPerDayPerWorkspace(2);
        authProperties.setInvitationRateLimitPerDayPerEmail(1);
        long id = invite(workspace, ownerToken, email("once"), "MEMBER", List.of()).getBody().at("/data/id").asLong();

        for (int attempt = 0; attempt < 4; attempt++) {
            ResponseEntity<JsonNode> refused = resend(workspace, id, ownerToken);
            assertError(refused, HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED");
            assertThat(refused.getBody().at("/error/message").asText()).contains("this address");
        }

        assertThat(invite(workspace, ownerToken, email("second"), "MEMBER", List.of()).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        assertThat(invite(workspace, ownerToken, email("third"), "MEMBER", List.of()).getBody().at("/error/message").asText())
                .contains("this workspace");
    }

    @Test
    void theInvitationEndpointsShareALimitPerClientAddress() {
        authProperties.setInvitationRateLimitPerHourPerIp(3);
        String unknown = "B".repeat(43);

        assertError(preview(unknown), HttpStatus.BAD_REQUEST, "INVALID_TOKEN");
        assertError(register(unknown, "inv-ip-" + shortId(), PASSWORD), HttpStatus.BAD_REQUEST, "INVALID_TOKEN");
        assertError(accept(unknown, ownerToken), HttpStatus.BAD_REQUEST, "INVALID_TOKEN");
        for (ResponseEntity<JsonNode> refused : everyUseOf(unknown, ownerId)) {
            assertError(refused, HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED");
            assertThat(refused.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isNotBlank();
        }
    }

    /* ── Helpers ────────────────────────────────────────────── */

    private static String invitations(long workspaceId) {
        return "/api/v1/workspaces/" + workspaceId + "/invitations";
    }

    private ResponseEntity<JsonNode> invite(long workspaceId, String token, String email, String role,
                                            List<Map<String, Object>> projectRoles) {
        return exchange(HttpMethod.POST, invitations(workspaceId), token,
                Map.of("email", email, "role", role, "project_roles", projectRoles));
    }

    private ResponseEntity<JsonNode> resend(long workspaceId, long id, String token) {
        return exchange(HttpMethod.POST, invitations(workspaceId) + "/" + id + "/resend", token, null);
    }

    private ResponseEntity<JsonNode> revoke(long workspaceId, long id, String token) {
        return exchange(HttpMethod.DELETE, invitations(workspaceId) + "/" + id, token, null);
    }

    private JsonNode list(long workspaceId, String token) {
        ResponseEntity<JsonNode> listed = get(invitations(workspaceId), token);
        assertThat(listed.getStatusCode()).as("%s", listed.getBody()).isEqualTo(HttpStatus.OK);
        return listed.getBody().at("/data");
    }

    private ResponseEntity<JsonNode> preview(String token) {
        return exchange(HttpMethod.POST, INVITATIONS + "preview", null, Map.of("token", token));
    }

    private ResponseEntity<JsonNode> accept(String token, String session) {
        return exchange(HttpMethod.POST, INVITATIONS + "accept", session, Map.of("token", token));
    }

    private ResponseEntity<JsonNode> register(String token, String username, String password) {
        return exchange(HttpMethod.POST, INVITATIONS + "register", null,
                Map.of("token", token, "username", username, "password", password, "locale", "en"));
    }

    /** The three things a token can be used for. */
    private List<ResponseEntity<JsonNode>> everyUseOf(String token, long userId) {
        return List.of(preview(token), accept(token, tokenForUser(userId)),
                register(token, "inv-never-" + shortId(), PASSWORD));
    }

    private String inviteAndReadToken(String email, String role) throws Exception {
        return inviteAndReadToken(email, role, List.of());
    }

    /** Invites as the owner and reads the token from the mail that arrives; earlier mails are dropped. */
    private String inviteAndReadToken(String email, String role, List<Map<String, Object>> projectRoles) throws Exception {
        clearMailpit();
        ResponseEntity<JsonNode> created = invite(workspace, ownerToken, email, role, projectRoles);
        assertThat(created.getStatusCode()).as("%s", created.getBody()).isEqualTo(HttpStatus.CREATED);
        return tokenFromMail(email);
    }

    private String tokenFromMail(String email) throws Exception {
        JsonNode mail = awaitMessageFor(email, "FaultLens");
        String token = extractToken(INVITE_LINK, mail.at("/HTML").asText());
        assertThat(extractToken(INVITE_LINK, mail.at("/Text").asText())).isEqualTo(token);
        return token;
    }

    private long account(String name, String email, boolean verified, Long managedBy) {
        return createActivatedUser("inv-" + name + "-" + shortId(), email, PASSWORD, "en", managedBy, verified);
    }

    /** Another company of somebody else, to manage an account. */
    private long company() {
        long boss = account("boss", email("boss"), true, null);
        return provisionWorkspace(boss, "boss", WorkspaceType.COMPANY, "Company " + shortId()).workspaceId();
    }

    private void join(long workspaceId, long userId, String role) {
        owner.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, ?)", workspaceId, userId, role);
    }

    private void expire(long invitationId) {
        owner.update("UPDATE workspace_invitations SET created_at = now() - interval '8 days', "
                + "expires_at = now() - interval '1 minute' WHERE id = ?", invitationId);
    }

    private long projectOf(long workspaceId) {
        return owner.queryForObject("SELECT min(id) FROM projects WHERE workspace_id = ?", Long.class, workspaceId);
    }

    private String roleIn(long workspaceId, long userId) {
        return owner.queryForObject("SELECT role FROM workspace_members WHERE workspace_id = ? AND user_id = ?",
                String.class, workspaceId, userId);
    }

    private long memberships(long workspaceId, long userId) {
        return owner.queryForObject("SELECT count(*) FROM workspace_members WHERE workspace_id = ? AND user_id = ?",
                Long.class, workspaceId, userId);
    }

    private long openInvitations(long workspaceId, String email) {
        return owner.queryForObject("SELECT count(*) FROM workspace_invitations WHERE workspace_id = ? AND email = ? "
                + "AND accepted_at IS NULL AND revoked_at IS NULL", Long.class, workspaceId, email);
    }

    private long usersNamed(String username) {
        return owner.queryForObject("SELECT count(*) FROM users WHERE username = ?", Long.class, username);
    }

    private long trackUser(String username) {
        long id = owner.queryForObject("SELECT id FROM users WHERE username = ?", Long.class, username);
        createdUsers.add(id);
        return id;
    }

    private static List<Map<String, Object>> projectRole(long projectId, String role) {
        return List.of(Map.of("project_id", projectId, "role", role));
    }

    private static String email(String local) {
        return local + "-" + shortId() + "@corp.test";
    }

    /** Holds the workspace's lock until {@code call} waits for it, then makes the change and commits. */
    private ResponseEntity<JsonNode> changeWhileItWaits(String change, Supplier<ResponseEntity<JsonNode>> call)
            throws Exception {
        return whileItWaits(sql -> sql.execute(change), call);
    }

    private interface LockedStep {
        void run(Statement sql) throws Exception;
    }

    /** Holds the workspace's lock until {@code call} waits for it, then takes the step and commits. */
    private ResponseEntity<JsonNode> whileItWaits(LockedStep step, Supplier<ResponseEntity<JsonNode>> call) throws Exception {
        try (Connection holder = owner.getDataSource().getConnection(); Statement sql = holder.createStatement()) {
            holder.setAutoCommit(false);
            sql.execute("SELECT 1 FROM workspaces WHERE id = " + workspace + " FOR UPDATE");
            CompletableFuture<ResponseEntity<JsonNode>> answer = CompletableFuture.supplyAsync(call);
            awaitWaiting(1, answer);
            step.run(sql);
            holder.commit();
            return answer.get(30, TimeUnit.SECONDS);
        }
    }

    private void changeRole(long userId, String role) {
        ResponseEntity<JsonNode> changed = roleChange(userId, role, adminToken());
        assertThat(changed.getStatusCode()).as("%s", changed.getBody()).isEqualTo(HttpStatus.OK);
    }

    private ResponseEntity<JsonNode> roleChange(long userId, String role, String admin) {
        return exchange(HttpMethod.PUT, "/api/v1/platform/users/" + userId + "/role", admin, Map.of("role", role));
    }

    /** By a manager of the default workspace who is no platform administrator. */
    private ResponseEntity<JsonNode> resetPassword(long userId, long managerId) {
        return exchange(HttpMethod.POST, "/api/v1/workspaces/" + DEFAULT_WORKSPACE_ID + "/members/" + userId
                + "/reset-password", tokenForUser(managerId), Map.of("temporary_password", "Taken-Over-1!"));
    }

    private Long managedBy(long userId) {
        return owner.queryForObject("SELECT managed_by_workspace_id FROM users WHERE id = ?", Long.class, userId);
    }

    @SafeVarargs
    private static List<ResponseEntity<JsonNode>> race(Supplier<ResponseEntity<JsonNode>>... calls) throws Exception {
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
                results.add(future.get(60, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private static void assertError(ResponseEntity<JsonNode> response, HttpStatus status, String code) {
        assertThat(response.getStatusCode().value()).as("%s", response.getBody()).isEqualTo(status.value());
        assertThat(response.getBody().at("/error/code").asText()).isEqualTo(code);
    }
}
