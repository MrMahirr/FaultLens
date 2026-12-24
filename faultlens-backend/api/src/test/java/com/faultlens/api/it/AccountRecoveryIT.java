package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.api.config.DatabaseInitializer;
import com.faultlens.api.oauth.LinkResult;
import com.faultlens.api.workspace.WorkspaceProvisioner.ProvisionedWorkspace;
import com.faultlens.api.workspace.WorkspaceType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;

/**
 * Hardening of the account self-service flows after the P11 / 17 security review: account recovery
 * cancels a pending e-mail change (and offers a one-click cancel link), e-mail change requests are
 * rate limited, the last platform administrator and the default workspace are protected, a deleted
 * account's former username disappears from stored rows and responses, and a deleted account's
 * still-valid access token reaches nothing.
 */
class AccountRecoveryIT extends AbstractAccountIT {
    private static final Pattern CANCEL_LINK =
            Pattern.compile("http://localhost:3000/cancel-email-change#token=([A-Za-z0-9_-]+)");
    private static final Pattern VERIFY_LINK =
            Pattern.compile("http://localhost:3000/verify-email#token=([A-Za-z0-9_-]+)");
    private static final Pattern INVITE_LINK =
            Pattern.compile("http://localhost:3000/invite#token=([A-Za-z0-9_-]+)");

    @Autowired
    private DatabaseInitializer databaseInitializer;

    /* ── M1: recovery cancels a pending e-mail change ───────── */

    @Test
    void passwordResetCancelsPendingEmailChange() throws Exception {
        String suffix = shortId();
        String username = "rst-" + suffix;
        String oldEmail = "rst." + suffix + "@example.test";
        String password = "Reset-Pass-1!";
        long userId = createActivatedUser(username, oldEmail, password, "en", null, true);
        String jwt = login(oldEmail, password).getBody().at("/data/token").asText();
        PendingChange change = requestEmailChange(jwt, username, oldEmail, "rst.new." + suffix + "@example.test", password);

        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/forgot-password", null, Map.of("email", oldEmail))
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        String resetToken = extractToken(RESET_LINK, awaitMessageFor(oldEmail, "Reset your password").at("/HTML").asText());
        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/reset-password", null,
                Map.of("token", resetToken, "new_password", "Reset-Pass-2!")).getStatusCode()).isEqualTo(HttpStatus.OK);

        assertPendingChangeCancelled(userId, change);
    }

    @Test
    void changePasswordRevokeAllAndAdminResetEachCancelPendingEmailChange() throws Exception {
        String admin = adminToken();
        Map<String, BiFunction<Long, String, ResponseEntity<JsonNode>>> recoveries = Map.of(
                "change-password", (id, jwt) -> exchange(HttpMethod.PUT, "/api/v1/auth/password", jwt,
                        Map.of("current_password", "Recover-Pass-1!", "new_password", "Recover-Pass-2!")),
                "revoke-all", (id, jwt) -> exchange(HttpMethod.POST, "/api/v1/auth/sessions/revoke-all", jwt, null),
                "admin-reset", (id, jwt) -> exchange(HttpMethod.POST, "/api/v1/platform/users/" + id + "/reset-password",
                        admin, Map.of("password", "Admin-Set-Pass-1!")));
        for (var recovery : recoveries.entrySet()) {
            clearMailpit();
            clearRedisAuthState();
            String suffix = shortId();
            String username = "rec-" + suffix;
            String oldEmail = "rec." + suffix + "@example.test";
            long userId = createActivatedUser(username, oldEmail, "Recover-Pass-1!", "en", null, true);
            String jwt = login(oldEmail, "Recover-Pass-1!").getBody().at("/data/token").asText();
            PendingChange change = requestEmailChange(
                    jwt, username, oldEmail, "rec.new." + suffix + "@example.test", "Recover-Pass-1!");

            ResponseEntity<JsonNode> done = recovery.getValue().apply(userId, jwt);
            assertThat(done.getStatusCode().is2xxSuccessful()).as(recovery.getKey()).isTrue();

            assertPendingChangeCancelled(userId, change);
        }
    }

    @Test
    void passwordSetupCompletionCancelsPendingChangeAndBurnsDeletionLink() throws Exception {
        String suffix = shortId();
        String email = "gset." + suffix + "@gmail.com";
        long userId = createActivatedUser("gset-" + suffix, email, null, "en", null, true);
        String jwt = tokenForUser(userId);
        // A passwordless account cannot request a change itself; the row may still hold one.
        owner.update("UPDATE users SET pending_email = ?, pending_email_requested_at = now() WHERE id = ?",
                "gset.new." + suffix + "@example.test", userId);

        assertThat(exchange(HttpMethod.POST, "/api/v1/account/delete", jwt, null).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);
        String deleteToken = extractToken(DELETE_LINK, awaitMessageFor(email, "Confirm account deletion").at("/HTML").asText());
        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/password/setup", jwt, null).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);
        String setupToken = extractToken(RESET_LINK, awaitMessageFor(email, "Set your password").at("/HTML").asText());
        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/reset-password", null,
                Map.of("token", setupToken, "new_password", "Setup-Pass-1!")).getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(owner.queryForObject("SELECT pending_email FROM users WHERE id = ?", String.class, userId)).isNull();
        ResponseEntity<JsonNode> confirmDelete = exchange(
                HttpMethod.POST, "/api/v1/account/delete/confirm", null, Map.of("token", deleteToken));
        assertThat(confirmDelete.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(confirmDelete.getBody().at("/error/code").asText()).isEqualTo("INVALID_TOKEN");
        assertThat(owner.queryForObject("SELECT deleted_at FROM users WHERE id = ?", Object.class, userId)).isNull();
    }

    @Test
    void cancelLinkFromTheOldAddressCancelsOnceAndPreviewDoesNotConsumeTheConfirmLink() throws Exception {
        String suffix = shortId();
        String username = "cxl-" + suffix;
        String oldEmail = "cxl." + suffix + "@example.test";
        String newEmail = "cxl.new." + suffix + "@example.test";
        String password = "Cancel-Link-1!";
        long userId = createActivatedUser(username, oldEmail, password, "en", null, true);
        String jwt = login(oldEmail, password).getBody().at("/data/token").asText();
        PendingChange change = requestEmailChange(jwt, username, oldEmail, newEmail, password);

        // Preview accepts both confirm and cancel links, shows whose account the address is about to join, and is repeatable.
        for (String token : List.of(change.confirmToken(), change.confirmToken(),
                change.cancelToken(), change.cancelToken())) {
            ResponseEntity<JsonNode> preview = exchange(
                    HttpMethod.POST, "/api/v1/auth/email/change/preview", null, Map.of("token", token));
            assertThat(preview.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(preview.getBody().at("/data/username").asText()).isEqualTo(username);
            assertThat(preview.getBody().at("/data/new_email_masked").asText()).isEqualTo("c***@e***.test");
        }

        ResponseEntity<JsonNode> cancelled = exchange(
                HttpMethod.POST, "/api/v1/auth/email/change/cancel", null, Map.of("token", change.cancelToken()));
        assertThat(cancelled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(cancelled.getBody().at("/data/status").asText()).isEqualTo("EMAIL_CHANGE_CANCELLED");

        assertPendingChangeCancelled(userId, change);
        ResponseEntity<JsonNode> again = exchange(
                HttpMethod.POST, "/api/v1/auth/email/change/cancel", null, Map.of("token", change.cancelToken()));
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(again.getBody().at("/error/code").asText()).isEqualTo("INVALID_TOKEN");
        for (String token : List.of(change.confirmToken(), change.cancelToken())) {
            ResponseEntity<JsonNode> stalePreview = exchange(
                    HttpMethod.POST, "/api/v1/auth/email/change/preview", null, Map.of("token", token));
            assertThat(stalePreview.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(stalePreview.getBody().at("/error/code").asText()).isEqualTo("INVALID_TOKEN");
        }
    }

    /* ── M3: e-mail change requests are rate limited ────────── */

    @Test
    void emailChangeRequestsAreRateLimitedPerTargetAddressAndPerAccount() throws Exception {
        String suffix = shortId();
        String username = "rl-" + suffix;
        String email = "rl." + suffix + "@example.test";
        String password = "Rate-Limit-1!";
        createActivatedUser(username, email, password, "en", null, true);
        String jwt = login(email, password).getBody().at("/data/token").asText();

        String target = "rl.target." + suffix + "@example.test";
        for (int i = 0; i < 3; i++) {
            assertThat(changeEmail(jwt, username, target, password).getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        ResponseEntity<JsonNode> perAddress = changeEmail(jwt, username, target, password);
        assertThat(perAddress.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(perAddress.getBody().at("/error/code").asText()).isEqualTo("RATE_LIMITED");
        assertThat(perAddress.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isNotBlank();

        clearRedisAuthState();
        for (int i = 0; i < 5; i++) {
            assertThat(changeEmail(jwt, username, "rl." + i + "." + suffix + "@example.test", password)
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        ResponseEntity<JsonNode> perAccount = changeEmail(jwt, username, "rl.6." + suffix + "@example.test", password);
        assertThat(perAccount.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(perAccount.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isNotBlank();
    }

    /* ── L5: an unactivated registration does not block a change ─ */

    @Test
    void emailChangeReplacesAnUnactivatedRegistrationOfTheSameAddress() throws Exception {
        String suffix = shortId();
        String username = "ua-" + suffix;
        String email = "ua." + suffix + "@example.test";
        String target = "ua.target." + suffix + "@example.test";
        String password = "Unactivated-1!";
        long userId = createActivatedUser(username, email, password, "en", null, true);
        long squatter = owner.queryForObject("""
                INSERT INTO users (username, email, password, role, platform_admin, must_change_password, created_at, locale)
                VALUES (?, ?, NULL, 'VIEWER', false, false, now(), 'en') RETURNING id
                """, Long.class, "sq-" + suffix, target);
        createdUsers.add(squatter);
        String jwt = login(email, password).getBody().at("/data/token").asText();

        PendingChange change = requestEmailChange(jwt, username, email, target, password);
        ResponseEntity<JsonNode> confirmed = exchange(
                HttpMethod.POST, "/api/v1/auth/email/change/confirm", null, Map.of("token", change.confirmToken()));

        assertThat(confirmed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(owner.queryForObject("SELECT email FROM users WHERE id = ?", String.class, userId)).isEqualTo(target);
        assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE id = ?", Long.class, squatter)).isZero();
    }

    /* ── M2: last platform admin and the default workspace ──── */

    @Test
    void theLastPlatformAdminCannotDeleteTheirAccountButAnotherAdminCan() {
        String adminJwt = adminToken();
        assertThat(owner.queryForObject(
                "SELECT count(*) FROM users WHERE platform_admin AND deleted_at IS NULL", Long.class))
                .as("precondition: the IT admin is the only platform admin").isEqualTo(1L);

        ResponseEntity<JsonNode> refused = exchange(HttpMethod.POST, "/api/v1/account/delete", adminJwt,
                Map.of("password", ADMIN_PASSWORD));
        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(refused.getBody().at("/error/code").asText()).isEqualTo("LAST_PLATFORM_ADMIN");

        String suffix = shortId();
        String email = "adm." + suffix + "@example.test";
        long secondAdmin = createActivatedUser("adm-" + suffix, email, "Second-Admin-1!", "en", null, true);
        owner.update("UPDATE users SET platform_admin = true, role = 'ADMIN' WHERE id = ?", secondAdmin);
        owner.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (1, ?, 'ADMIN')", secondAdmin);
        String secondJwt = login(email, "Second-Admin-1!").getBody().at("/data/token").asText();

        ResponseEntity<JsonNode> deleted = exchange(HttpMethod.POST, "/api/v1/account/delete", secondJwt,
                Map.of("password", "Second-Admin-1!"));
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(owner.queryForObject("SELECT platform_admin FROM users WHERE id = ?", Boolean.class, secondAdmin))
                .isFalse();
        assertThat(owner.queryForObject("SELECT deleted_at FROM workspaces WHERE id = 1", Object.class)).isNull();
    }

    @Test
    void theSoleMemberOfTheDefaultWorkspaceIsRefusedAndItIsNeverSoftDeleted() {
        List<Map<String, Object>> workspaceMembers =
                owner.queryForList("SELECT user_id, role FROM workspace_members WHERE workspace_id = 1");
        List<Map<String, Object>> projectMembers =
                owner.queryForList("SELECT user_id, role FROM project_members WHERE project_id = 1");
        try {
            owner.update("DELETE FROM project_members WHERE project_id = 1");
            owner.update("DELETE FROM workspace_members WHERE workspace_id = 1");
            String suffix = shortId();
            String email = "dws." + suffix + "@example.test";
            long userId = createActivatedUser("dws-" + suffix, email, "Default-Ws-1!", "en", null, true);
            owner.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (1, ?, 'OWNER')", userId);
            String jwt = login(email, "Default-Ws-1!").getBody().at("/data/token").asText();

            ResponseEntity<JsonNode> refused = exchange(HttpMethod.POST, "/api/v1/account/delete", jwt,
                    Map.of("password", "Default-Ws-1!"));

            assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(refused.getBody().at("/error/code").asText()).isEqualTo("DEFAULT_WORKSPACE_OWNER");
            assertThat(owner.queryForObject("SELECT deleted_at FROM workspaces WHERE id = 1", Object.class)).isNull();
            assertThat(owner.queryForObject("SELECT deleted_at FROM users WHERE id = ?", Object.class, userId)).isNull();
        } finally {
            owner.update("DELETE FROM workspace_members WHERE workspace_id = 1");
            for (Map<String, Object> member : workspaceMembers) {
                owner.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (1, ?, ?)",
                        member.get("user_id"), member.get("role"));
            }
            for (Map<String, Object> member : projectMembers) {
                owner.update("INSERT INTO project_members (project_id, user_id, role) VALUES (1, ?, ?) "
                        + "ON CONFLICT DO NOTHING", member.get("user_id"), member.get("role"));
            }
        }
    }

    /* ── M4: a deleted account's former name is gone ────────── */

    @Test
    void aDeletedAccountsFormerUsernameIsGoneFromStoredRowsAndResponsesEvenAfterReuse() throws Exception {
        String suffix = shortId();
        String username = "gone-" + suffix;
        String email = "gone." + suffix + "@example.test";
        String password = "Gone-Pass-1!";
        long userId = createActivatedUser(username, email, password, "en", null, true);
        long colleagueId = createActivatedUser("keep-" + suffix, "keep." + suffix + "@example.test", "Keep-Pass-1!",
                "en", null, true);
        ProvisionedWorkspace shared = provisionWorkspace(colleagueId, "keep-" + suffix, WorkspaceType.COMPANY,
                "Shared " + suffix);
        long projectId = shared.projectId();
        owner.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, 'MEMBER')",
                shared.workspaceId(), userId);
        owner.update("INSERT INTO project_members (project_id, user_id, role) VALUES (?, ?, 'EDITOR')", projectId, userId);
        long mine = insertGroup(shared, "fp-mine-" + suffix);
        long theirs = insertGroup(shared, "fp-theirs-" + suffix);
        owner.update("UPDATE log_groups SET resolved_by = ?, resolved_by_user_id = ? WHERE id = ?", username, userId, theirs);
        owner.update("""
                INSERT INTO api_keys (workspace_id, project_id, name, prefix, secret_hash, scopes, created_by, created_by_user_id)
                VALUES (?, ?, 'their key', ?, 'hash', 'alarms:read', ?, ?)
                """, shared.workspaceId(), projectId, "p" + suffix, username, userId);
        owner.update("""
                INSERT INTO alarm_rules (workspace_id, project_id, name, type, severity, pattern, enabled, created_by, created_by_user_id)
                VALUES (?, ?, 'their rule', 'PATTERN', 'INFO', 'boom', false, ?, ?)
                """, shared.workspaceId(), projectId, username, userId);

        String jwt = login(email, password).getBody().at("/data/token").asText();
        String colleagueJwt = login("keep." + suffix + "@example.test", "Keep-Pass-1!").getBody().at("/data/token").asText();
        assertThat(exchangeInProject(projectId, HttpMethod.PUT, "/api/v1/logs/groups/" + mine + "/assignee", jwt,
                Map.of("assignee", username)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(exchangeInProject(projectId, HttpMethod.PUT, "/api/v1/logs/groups/" + theirs + "/assignee",
                colleagueJwt, Map.of("assignee", username)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(exchangeInProject(projectId, HttpMethod.POST, "/api/v1/logs/groups/" + mine + "/comments", jwt,
                Map.of("body", "on it")).getStatusCode()).isEqualTo(HttpStatus.CREATED);

        assertThat(exchange(HttpMethod.POST, "/api/v1/account/delete", jwt, Map.of("password", password))
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        // Stored rows: the former name is replaced by the anonymized one everywhere this account is linked.
        String anonymized = owner.queryForObject("SELECT username FROM users WHERE id = ?", String.class, userId);
        assertThat(anonymized).isEqualTo("deleted-" + userId);
        assertThat(owner.queryForObject("""
                SELECT (SELECT count(*) FROM log_groups WHERE assignee = ? OR resolved_by = ?)
                     + (SELECT count(*) FROM log_group_comments WHERE author = ?)
                     + (SELECT count(*) FROM log_group_events WHERE actor = ? OR payload->>'assignee' = ?)
                     + (SELECT count(*) FROM api_keys WHERE created_by = ?)
                     + (SELECT count(*) FROM alarm_rules WHERE created_by = ?)
                """, Long.class, username, username, username, username, username, username, username)).isZero();
        assertThat(owner.queryForObject("SELECT assignee FROM log_groups WHERE id = ?", String.class, mine))
                .isEqualTo(anonymized);

        // The name is free again and taken by somebody else: old rows must not show it.
        createActivatedUser(username, "reuse." + suffix + "@example.test", "Reuse-Pass-1!", "en", null, true);

        JsonNode group = exchangeInProject(projectId, HttpMethod.GET, "/api/v1/logs/groups/" + mine, colleagueJwt, null).getBody();
        assertThat(group.at("/data/assignee").isNull()).isTrue();
        assertThat(group.at("/data/assignee_deleted").asBoolean()).isTrue();
        JsonNode resolved = exchangeInProject(projectId, HttpMethod.GET, "/api/v1/logs/groups/" + theirs, colleagueJwt, null)
                .getBody();
        assertThat(resolved.at("/data/resolved_by").isNull()).isTrue();
        assertThat(resolved.at("/data/resolved_by_deleted").asBoolean()).isTrue();

        JsonNode theirEvents = exchangeInProject(projectId, HttpMethod.GET,
                "/api/v1/logs/groups/" + theirs + "/events", colleagueJwt, null).getBody();
        JsonNode assigned = theirEvents.at("/data/0");
        assertThat(assigned.at("/type").asText()).isEqualTo("ASSIGNED");
        assertThat(assigned.at("/actor").asText()).isEqualTo("keep-" + suffix);
        assertThat(assigned.at("/assignee").isNull()).isTrue();
        assertThat(assigned.at("/assignee_deleted").asBoolean()).isTrue();
        JsonNode mineEvents = exchangeInProject(projectId, HttpMethod.GET,
                "/api/v1/logs/groups/" + mine + "/events", colleagueJwt, null).getBody();
        // Newest first: the comment, then the self-assignment; both by the deleted account.
        assertThat(mineEvents.at("/data").size()).isEqualTo(2);
        for (JsonNode event : mineEvents.at("/data")) {
            assertThat(event.at("/actor").isNull()).isTrue();
            assertThat(event.at("/actor_deleted").asBoolean()).isTrue();
        }
        JsonNode selfAssigned = mineEvents.at("/data/1");
        assertThat(selfAssigned.at("/type").asText()).isEqualTo("ASSIGNED");
        assertThat(selfAssigned.at("/assignee").isNull()).isTrue();
        assertThat(selfAssigned.at("/assignee_deleted").asBoolean()).isTrue();

        JsonNode keys = exchangeInProject(projectId, HttpMethod.GET, "/api/v1/api-keys", colleagueJwt, null).getBody();
        assertThat(keys.at("/data/0/created_by").isNull()).isTrue();
        assertThat(keys.at("/data/0/created_by_deleted").asBoolean()).isTrue();
        JsonNode rules = exchangeInProject(projectId, HttpMethod.GET, "/api/v1/alarms/rules", colleagueJwt, null).getBody();
        JsonNode comments = exchangeInProject(projectId, HttpMethod.GET,
                "/api/v1/logs/groups/" + mine + "/comments", colleagueJwt, null).getBody();

        String quoted = "\"" + username + "\"";
        for (JsonNode response : List.of(group, resolved, theirEvents, mineEvents, keys, rules, comments)) {
            assertThat(response.toString()).doesNotContain(quoted).doesNotContain(anonymized);
        }
    }

    @Test
    void anonymizationAvoidsALegacyAccountThatAlreadyHasTheDeletedName() {
        String suffix = shortId();
        String email = "clash." + suffix + "@example.test";
        long userId = createActivatedUser("clash-" + suffix, email, "Clash-Pass-1!", "en", null, true);
        // Older than the reserved prefix: such a name can no longer be chosen, but may exist.
        createActivatedUser("deleted-" + userId, null, null, "en", null, false);
        String jwt = login(email, "Clash-Pass-1!").getBody().at("/data/token").asText();

        assertThat(exchange(HttpMethod.POST, "/api/v1/account/delete", jwt, Map.of("password", "Clash-Pass-1!"))
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        assertThat(owner.queryForObject("SELECT username FROM users WHERE id = ?", String.class, userId))
                .startsWith("deleted-" + userId + "-");
    }

    /* ── T2 / L1 / L4: leftovers of a pending or deleted account ─ */

    @Test
    void anUnconfirmedPendingAddressNeitherReceivesResetsNorMatchesGoogle() throws Exception {
        String suffix = shortId();
        String username = "inert-" + suffix;
        String email = "inert." + suffix + "@example.test";
        String pending = "inert.pending." + suffix + "@example.test";
        String password = "Inert-Pass-1!";
        long userId = createActivatedUser(username, email, password, "en", null, true);
        String jwt = login(email, password).getBody().at("/data/token").asText();
        requestEmailChange(jwt, username, email, pending, password);
        clearMailpit();

        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/forgot-password", null, Map.of("email", pending))
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/forgot-password", null, Map.of("email", email))
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        awaitMessageFor(email, "Reset your password");
        assertThat(listMailpitMessages()).noneMatch(message -> message.toString().contains(pending));
        assertThat(owner.queryForObject("SELECT count(*) FROM auth_tokens WHERE user_id = ? AND type = 'PASSWORD_RESET'",
                Long.class, userId)).isEqualTo(1L);

        authProperties.setRegistrationEnabled(false);
        LinkResult google = googleAccountLinker.resolve(fakeOidcUser("sub-inert-" + suffix, pending, "en"));
        assertThat(google.outcome()).isEqualTo(LinkResult.Outcome.REGISTRATION_DISABLED);
        assertThat(owner.queryForObject("SELECT count(*) FROM user_identities WHERE user_id = ?", Long.class, userId))
                .isZero();
    }

    @Test
    void aDeletedAccountsStillValidAccessTokenReachesNothing() {
        String suffix = shortId();
        String username = "ghost-" + suffix;
        String email = "ghost." + suffix + "@example.test";
        String password = "Ghost-Pass-1!";
        long userId = createActivatedUser(username, email, password, "en", null, true);
        long colleagueId = createActivatedUser("host-" + suffix, "host." + suffix + "@example.test", "Host-Pass-1!",
                "en", null, true);
        ProvisionedWorkspace shared = provisionWorkspace(colleagueId, "host-" + suffix, WorkspaceType.COMPANY,
                "Host " + suffix);
        owner.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, 'MEMBER')",
                shared.workspaceId(), userId);
        owner.update("INSERT INTO project_members (project_id, user_id, role) VALUES (?, ?, 'VIEWER')",
                shared.projectId(), userId);
        String jwt = login(email, password).getBody().at("/data/token").asText();
        assertThat(exchangeInProject(shared.projectId(), HttpMethod.GET, "/api/v1/alarms", jwt, null).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        assertThat(exchange(HttpMethod.POST, "/api/v1/account/delete", jwt, Map.of("password", password))
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        for (ResponseEntity<JsonNode> denied : List.of(
                get("/api/v1/auth/profile", jwt),
                get("/api/v1/settings/notifications", jwt),
                get("/api/v1/account/identities", jwt),
                exchange(HttpMethod.PUT, "/api/v1/auth/password", jwt,
                        Map.of("current_password", password, "new_password", "Ghost-Pass-2!")),
                exchange(HttpMethod.POST, "/api/v1/auth/sessions/revoke-all", jwt, null))) {
            assertThat(denied.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        }
        ResponseEntity<JsonNode> project = exchangeInProject(shared.projectId(), HttpMethod.GET, "/api/v1/alarms", jwt, null);
        assertThat(project.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(project.getBody().at("/error/code").asText()).isEqualTo("PROJECT_NOT_FOUND");

        String admin = adminToken();
        for (ResponseEntity<JsonNode> missing : List.of(
                exchange(HttpMethod.POST, "/api/v1/platform/users/" + userId + "/reset-password", admin,
                        Map.of("password", "Admin-Set-Pass-1!")),
                exchange(HttpMethod.PUT, "/api/v1/platform/users/" + userId + "/role", admin, Map.of("role", "EDITOR")))) {
            assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(missing.getBody().at("/error/code").asText()).isEqualTo("USER_NOT_FOUND");
        }
        assertThat(owner.queryForObject("SELECT password FROM users WHERE id = ?", String.class, userId)).isNull();
    }

    @Test
    void databaseInitializerDoesNotResurrectAdminWhenAnotherLivePlatformAdminExists() {
        String suffix = shortId();
        long otherAdmin = createActivatedUser(
                "adm2-" + suffix, "adm2." + suffix + "@example.test", "Other-Admin-1!", "en", null, true);
        owner.update("UPDATE users SET platform_admin = true, role = 'ADMIN' WHERE id = ?", otherAdmin);
        long bootstrapId = owner.queryForObject("SELECT id FROM users WHERE username = 'admin'", Long.class);
        String parkedName = "admin-parked-" + suffix;
        try {
            owner.update("UPDATE users SET username = ?, deleted_at = now(), platform_admin = false WHERE id = ?",
                    parkedName, bootstrapId);

            databaseInitializer.run();

            assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE username = 'admin'", Long.class))
                    .as("bootstrap admin must not be resurrected while another live platform admin exists")
                    .isZero();
        } finally {
            owner.update("DELETE FROM users WHERE username = 'admin' AND id <> ?", bootstrapId);
            owner.update("UPDATE users SET username = 'admin', deleted_at = NULL, platform_admin = true WHERE id = ?",
                    bootstrapId);
        }
    }

    @Test
    void aPendingAddressIsStoredLowerCaseAndDiffersFromTheCurrentOne() {
        String suffix = shortId();
        String email = "chk." + suffix + "@example.test";
        long userId = createActivatedUser("chk-" + suffix, email, "Check-Pass-1!", "en", null, true);

        assertThatThrownBy(() -> owner.update("UPDATE users SET pending_email = ? WHERE id = ?",
                "Upper." + suffix + "@example.test", userId)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> owner.update("UPDATE users SET pending_email = ? WHERE id = ?", email, userId))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    /**
     * A confirmed change holds its own account and waits for the expired registration of the new address. A
     * request that is purging that registration must not go on to wait for the account ({@code resend} and
     * {@code register} with its present address do lock it), and the purged address is free, not taken.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void confirmingAnEmailChangeDoesNotDeadlockWithAPurge(boolean registers) throws Exception {
        authProperties.setRegistrationEnabled(true);
        String suffix = shortId();
        String username = "prg-" + suffix;
        String oldEmail = "prg." + suffix + "@example.test";
        String newEmail = "prg.new." + suffix + "@example.test";
        String password = "Purge-Pass-1!";
        long userId = createActivatedUser(username, oldEmail, password, "en", null, true);
        PendingChange change = requestEmailChange(tokenForUser(userId), username, oldEmail, newEmail, password);
        long expired = expiredRegistration(72);
        owner.update("UPDATE users SET email = ? WHERE id = ?", newEmail, expired);
        String registering = "prg-reg-" + suffix;

        whilePurging(expired, () -> registers
                        ? exchange(HttpMethod.POST, "/api/v1/auth/register", null, Map.of("username", registering, "email",
                                oldEmail, "password", password, "account_type", "PERSONAL", "workspace_name", "", "locale", "en"))
                        : exchange(HttpMethod.POST, "/api/v1/auth/resend-verification", null, Map.of("email", oldEmail)),
                HttpStatus.ACCEPTED, List.of(new Waiting(() -> exchange(HttpMethod.POST,
                        "/api/v1/auth/email/change/confirm", null, Map.of("token", change.confirmToken())), HttpStatus.OK)));

        owner.queryForList("SELECT id FROM users WHERE username = ?", Long.class, registering).forEach(createdUsers::add);
        assertThat(owner.queryForObject("SELECT email FROM users WHERE id = ?", String.class, userId)).isEqualTo(newEmail);
        assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE id = ?", Long.class, expired)).isZero();
    }

    /* ── P11 / 23 part 3B: foreign Google identities, staff pending e-mail, profile probe limits ── */

    @Test
    void allFourRecoveriesDropForeignGoogleIdentityWhileKeepingOwnAddressAndPasswordlessUnverified()
            throws Exception {
        String admin = adminToken();
        Map<String, BiFunction<Long, String, ResponseEntity<JsonNode>>> recoveries = new LinkedHashMap<>();
        recoveries.put("reset-password", (id, email) -> {
            assertThat(exchange(HttpMethod.POST, "/api/v1/auth/forgot-password", null, Map.of("email", email))
                    .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
            try {
                String token = extractToken(RESET_LINK,
                        awaitMessageFor(email, "Reset your password").at("/HTML").asText());
                return exchange(HttpMethod.POST, "/api/v1/auth/reset-password", null,
                        Map.of("token", token, "new_password", "Recovered-Pass-2!"));
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        });
        recoveries.put("change-password", (id, email) -> {
            String jwt = login(email, "Initial-Pass-1!").getBody().at("/data/token").asText();
            return exchange(HttpMethod.PUT, "/api/v1/auth/password", jwt,
                    Map.of("current_password", "Initial-Pass-1!", "new_password", "Recovered-Pass-2!"));
        });
        recoveries.put("revoke-all", (id, email) -> {
            String jwt = login(email, "Initial-Pass-1!").getBody().at("/data/token").asText();
            return exchange(HttpMethod.POST, "/api/v1/auth/sessions/revoke-all", jwt, null);
        });
        recoveries.put("admin-reset", (id, email) -> exchange(HttpMethod.POST,
                "/api/v1/platform/users/" + id + "/reset-password", admin,
                Map.of("password", "Admin-Temp-2!")));

        for (var entry : recoveries.entrySet()) {
            clearMailpit();
            clearRedisAuthState();
            authProperties.setRegistrationEnabled(false);
            String suffix = shortId();
            String ownEmail = "own." + suffix + "@example.test";
            String foreignEmail = "intruder." + suffix + "@gmail.com";
            String foreignSub = "sub-foreign-" + suffix;
            long userId = createActivatedUser("fid-" + suffix, ownEmail, "Initial-Pass-1!", "en", null, true);

            // Intruder links their own Google account to the victim's account.
            long epoch = refreshTokenStore.readEpoch(userId).orElseThrow();
            LinkResult linked = googleAccountLinker.linkToUser(userId, epoch,
                    fakeOidcUser(foreignSub, foreignEmail, "en"));
            assertThat(linked.outcome()).isEqualTo(LinkResult.Outcome.LINKED);
            assertThat(googleAccountLinker.resolve(fakeOidcUser(foreignSub, foreignEmail, "en")).outcome())
                    .isEqualTo(LinkResult.Outcome.SIGNED_IN);

            ResponseEntity<JsonNode> done = entry.getValue().apply(userId, ownEmail);
            assertThat(done.getStatusCode().is2xxSuccessful()).as(entry.getKey()).isTrue();

            // Foreign Google identity row is gone and sign-in with it no longer yields a session.
            assertThat(owner.queryForObject("SELECT count(*) FROM user_identities WHERE user_id = ?",
                    Long.class, userId)).as(entry.getKey()).isZero();
            LinkResult after = googleAccountLinker.resolve(fakeOidcUser(foreignSub, foreignEmail, "en"));
            assertThat(after.outcome()).as(entry.getKey()).isEqualTo(LinkResult.Outcome.REGISTRATION_DISABLED);
            assertThat(after.userId()).isNull();
        }

        // An identity whose stored e-mail matches users.email (case-insensitively) survives recovery.
        String ownSuffix = shortId();
        String ownEmail = "same." + ownSuffix + "@example.test";
        String ownSub = "sub-same-" + ownSuffix;
        long ownUser = createActivatedUser("same-" + ownSuffix, ownEmail, "Initial-Pass-1!", "en", null, true);
        owner.update("INSERT INTO user_identities (user_id, provider, subject, email) VALUES (?, 'google', ?, ?)",
                ownUser, ownSub, ownEmail.toUpperCase(Locale.ROOT));
        String ownJwt = login(ownEmail, "Initial-Pass-1!").getBody().at("/data/token").asText();
        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/sessions/revoke-all", ownJwt, null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(owner.queryForObject("SELECT count(*) FROM user_identities WHERE user_id = ?",
                Long.class, ownUser)).isEqualTo(1L);
        assertThat(googleAccountLinker.resolve(fakeOidcUser(ownSub, ownEmail, "en")).outcome())
                .isEqualTo(LinkResult.Outcome.SIGNED_IN);

        // Passwordless account with unverified e-mail keeps its identity so it is never left locked out.
        String keepSuffix = shortId();
        String keepSub = "sub-keep-" + keepSuffix;
        long keepUser = createActivatedUser("keep-" + keepSuffix, "unver." + keepSuffix + "@example.test",
                null, "en", null, false);
        owner.update("INSERT INTO user_identities (user_id, provider, subject, email) VALUES (?, 'google', ?, ?)",
                keepUser, keepSub, "other." + keepSuffix + "@gmail.com");
        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/sessions/revoke-all", tokenForUser(keepUser), null)
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(owner.queryForObject("SELECT count(*) FROM user_identities WHERE user_id = ?",
                Long.class, keepUser)).isEqualTo(1L);
    }

    @Test
    void explicitGoogleLinkMailsVerifiedAddressAndSkipsUnverifiedAutoLinkAndCreation() throws Exception {
        String suffix = shortId();
        String verifiedEmail = "lnk." + suffix + "@example.test";
        String googleEmail = "google." + suffix + "@gmail.com";
        long userId = createActivatedUser("lnk-" + suffix, verifiedEmail, "Link-Pass-1!", "en", null, true);

        long epoch = refreshTokenStore.readEpoch(userId).orElseThrow();
        assertThat(googleAccountLinker.linkToUser(userId, epoch,
                fakeOidcUser("sub-mail-" + suffix, googleEmail, "en")).outcome())
                .isEqualTo(LinkResult.Outcome.LINKED);

        JsonNode mail = awaitMessageFor(verifiedEmail, "A Google account was linked");
        assertThat(mail.at("/HTML").asText()).contains("g***@g***.com").contains("password");
        assertThat(mail.at("/Text").asText()).contains("g***@g***.com").contains("password");

        // Turkish locale check
        clearMailpit();
        String trEmail = "lnktr." + suffix + "@example.test";
        long trUser = createActivatedUser("lnktr-" + suffix, trEmail, "Link-Pass-1!", "tr", null, true);
        assertThat(googleAccountLinker.linkToUser(trUser, refreshTokenStore.readEpoch(trUser).orElseThrow(),
                fakeOidcUser("sub-mail-tr-" + suffix, "trgoogle." + suffix + "@gmail.com", "tr")).outcome())
                .isEqualTo(LinkResult.Outcome.LINKED);
        JsonNode trMail = awaitMessageFor(trEmail, "Bir Google hesabı bağlandı");
        assertThat(trMail.at("/HTML").asText()).contains("t***@g***.com");
        assertThat(trMail.at("/Text").asText()).contains("t***@g***.com");

        // Unverified account, automatic same-address link, and new Google account creation send NO link mail.
        clearMailpit();
        long unverifiedUser = createActivatedUser("lnkunv-" + suffix, "lnkunv." + suffix + "@example.test",
                "Link-Pass-1!", "en", null, false);
        assertThat(googleAccountLinker.linkToUser(unverifiedUser,
                refreshTokenStore.readEpoch(unverifiedUser).orElseThrow(),
                fakeOidcUser("sub-unv-" + suffix, "unvg." + suffix + "@gmail.com", "en")).outcome())
                .isEqualTo(LinkResult.Outcome.LINKED);

        String autoEmail = "auto." + suffix + "@gmail.com";
        createActivatedUser("auto-" + suffix, autoEmail, "Link-Pass-1!", "en", null, true);
        assertThat(googleAccountLinker.resolve(fakeOidcUser("sub-auto-" + suffix, autoEmail, "en")).outcome())
                .isEqualTo(LinkResult.Outcome.SIGNED_IN);

        authProperties.setRegistrationEnabled(true);
        LinkResult created = googleAccountLinker.resolve(
                fakeOidcUser("sub-new-" + suffix, "fresh." + suffix + "@gmail.com", "en"));
        assertThat(created.outcome()).isEqualTo(LinkResult.Outcome.CREATED);
        createdUsers.add(created.userId());
        createdWorkspaces.addAll(owner.queryForList(
                "SELECT workspace_id FROM workspace_members WHERE user_id = ?", Long.class, created.userId()));

        // Trigger one real mail and wait for it so the async mail executor drains, then confirm none of the above sent a link mail.
        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/forgot-password", null, Map.of("email", verifiedEmail))
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        awaitMessageFor(verifiedEmail, "Reset your password");
        assertThat(listMailpitMessages()).noneMatch(m -> m.at("/Subject").asText().contains("Google"));
    }

    @Test
    void staffCreatedWithEmailUsesPendingEmailDoesNotBlockOthersAndSurvivesFirstForcedPasswordChange()
            throws Exception {
        String suffix = shortId();
        String bossEmail = "boss." + suffix + "@corp.test";
        long bossId = createActivatedUser("boss-" + suffix, bossEmail, "Boss-Pass-1!", "en", null, true);
        String bossJwt = tokenForUser(bossId);
        ProvisionedWorkspace company = provisionWorkspace(bossId, "boss-" + suffix, WorkspaceType.COMPANY,
                "StaffCo " + suffix);
        long wsId = company.workspaceId();
        long invitedMember = createActivatedUser("invmem-" + suffix, "invmem." + suffix + "@corp.test",
                "Inv-Pass-1!", "en", null, true);
        owner.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, 'MEMBER')",
                wsId, invitedMember);
        owner.update("UPDATE users SET pending_email = ?, pending_email_requested_at = now() WHERE id = ?",
                "private.pending." + suffix + "@example.test", invitedMember);

        List<Long> staffIds = new ArrayList<>();
        try {
            // 1. Company creates staff S1 with address X: email is NULL, pending_email is X, confirmation mailed.
            String emailX = "owner.x." + suffix + "@example.test";
            ResponseEntity<JsonNode> s1Resp = createStaff(wsId, bossJwt, "staff1-" + suffix, emailX, "Temp-Pass-1!");
            assertThat(s1Resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            long s1Id = s1Resp.getBody().at("/data/user_id").asLong();
            staffIds.add(s1Id);
            assertThat(s1Resp.getBody().at("/data/email").isNull()).isTrue();
            assertThat(s1Resp.getBody().at("/data/pending_email").asText()).isEqualTo(emailX);
            String s1ConfirmToken = extractToken(EMAIL_CHANGE_LINK,
                    awaitMessageFor(emailX, "Confirm your new e-mail address").at("/HTML").asText());

            // Member list exposes pending_email for managed staff ONLY, never for an unmanaged member.
            JsonNode membersList = get("/api/v1/workspaces/" + wsId + "/members", bossJwt).getBody().at("/data");
            Map<Long, JsonNode> byId = new HashMap<>();
            membersList.forEach(m -> byId.put(m.at("/user_id").asLong(), m));
            assertThat(byId.get(s1Id).at("/pending_email").asText()).isEqualTo(emailX);
            assertThat(byId.get(invitedMember).at("/pending_email").isNull()).isTrue();

            // 2. Real owner of X can register and verify while S1 still works.
            clearMailpit();
            assertThat(exchange(HttpMethod.POST, "/api/v1/auth/register", null, Map.of(
                    "username", "realx-" + suffix, "email", emailX, "password", "RealX-Pass-1!",
                    "account_type", "PERSONAL", "workspace_name", "", "locale", "en")).getStatusCode())
                    .isEqualTo(HttpStatus.ACCEPTED);
            long realXId = owner.queryForObject("SELECT id FROM users WHERE username = ?", Long.class, "realx-" + suffix);
            createdUsers.add(realXId);
            String verifyTokenX = extractToken(VERIFY_LINK,
                    awaitMessageFor(emailX, "Verify your e-mail address").at("/HTML").asText());
            ResponseEntity<JsonNode> verifiedX = exchange(HttpMethod.POST, "/api/v1/auth/verify-email", null,
                    Map.of("token", verifyTokenX, "password", "RealX-Pass-1!"));
            assertThat(verifiedX.getStatusCode()).isEqualTo(HttpStatus.OK);
            createdWorkspaces.addAll(owner.queryForList(
                    "SELECT workspace_id FROM workspace_members WHERE user_id = ?", Long.class, realXId));
            assertThat(login("staff1-" + suffix, "Temp-Pass-1!").getStatusCode()).isEqualTo(HttpStatus.OK);

            // Confirming S1's link after real X registered fails with 409 EMAIL_TAKEN and never displaces X.
            ResponseEntity<JsonNode> lateConfirm = exchange(HttpMethod.POST, "/api/v1/auth/email/change/confirm",
                    null, Map.of("token", s1ConfirmToken));
            assertThat(lateConfirm.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(lateConfirm.getBody().at("/error/code").asText()).isEqualTo("EMAIL_TAKEN");
            assertThat(owner.queryForObject("SELECT email FROM users WHERE id = ?", String.class, realXId))
                    .isEqualTo(emailX);

            // 3. Creating staff S4 with ALREADY-REGISTERED address X returns identical 201 shape (no EMAIL_TAKEN).
            ResponseEntity<JsonNode> s4Resp = createStaff(wsId, bossJwt, "staff4-" + suffix, emailX, "Temp-Pass-1!");
            assertThat(s4Resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            staffIds.add(s4Resp.getBody().at("/data/user_id").asLong());
            assertThat(s4Resp.getBody().at("/data").propertyNames())
                    .containsExactlyInAnyOrderElementsOf(s1Resp.getBody().at("/data").propertyNames());
            assertThat(s4Resp.getBody().at("/data/email").isNull()).isTrue();
            assertThat(s4Resp.getBody().at("/data/pending_email").asText()).isEqualTo(emailX);

            // 4. Company creates staff S2 with address Y -> owner of Y signs in with Google cleanly; S2 keeps working.
            String emailY = "owner.y." + suffix + "@gmail.com";
            ResponseEntity<JsonNode> s2Resp = createStaff(wsId, bossJwt, "staff2-" + suffix, emailY, "Temp-Pass-1!");
            assertThat(s2Resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            staffIds.add(s2Resp.getBody().at("/data/user_id").asLong());
            LinkResult googleY = googleAccountLinker.resolve(fakeOidcUser("sub-y-" + suffix, emailY, "en"));
            assertThat(googleY.outcome()).isEqualTo(LinkResult.Outcome.CREATED);
            createdUsers.add(googleY.userId());
            createdWorkspaces.addAll(owner.queryForList(
                    "SELECT workspace_id FROM workspace_members WHERE user_id = ?", Long.class, googleY.userId()));
            assertThat(login("staff2-" + suffix, "Temp-Pass-1!").getStatusCode()).isEqualTo(HttpStatus.OK);

            // 5. Company creates staff S3 with address Z -> another workspace invites Z and Z registers; S3 keeps working.
            String emailZ = "owner.z." + suffix + "@example.test";
            ResponseEntity<JsonNode> s3Resp = createStaff(wsId, bossJwt, "staff3-" + suffix, emailZ, "Temp-Pass-1!");
            assertThat(s3Resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            staffIds.add(s3Resp.getBody().at("/data/user_id").asLong());
            ProvisionedWorkspace otherWs = provisionWorkspace(bossId, "other-" + suffix, WorkspaceType.COMPANY,
                    "OtherCo " + suffix);
            clearMailpit();
            assertThat(exchange(HttpMethod.POST, "/api/v1/workspaces/" + otherWs.workspaceId() + "/invitations",
                    bossJwt, Map.of("email", emailZ, "role", "MEMBER", "project_roles", List.of())).getStatusCode())
                    .isEqualTo(HttpStatus.CREATED);
            String inviteTokenZ = extractToken(INVITE_LINK,
                    awaitMessageFor(emailZ, "FaultLens").at("/HTML").asText());
            assertThat(exchange(HttpMethod.POST, "/api/v1/invitations/register", null, Map.of(
                    "token", inviteTokenZ, "username", "realz-" + suffix, "password", "RealZ-Pass-1!", "locale", "en"))
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
            createdUsers.add(owner.queryForObject("SELECT id FROM users WHERE username = ?", Long.class, "realz-" + suffix));
            assertThat(login("staff3-" + suffix, "Temp-Pass-1!").getStatusCode()).isEqualTo(HttpStatus.OK);

            // 6. Staff S5: re-issued temporary password + first forced password change KEEP pending_email;
            // confirmation makes it verified; subsequent real recovery drops a later pending_email.
            clearMailpit();
            String emailW = "staff.w." + suffix + "@example.test";
            ResponseEntity<JsonNode> s5Resp = createStaff(wsId, bossJwt, "staff5-" + suffix, emailW, "Temp-Pass-1!");
            assertThat(s5Resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            long s5Id = s5Resp.getBody().at("/data/user_id").asLong();
            staffIds.add(s5Id);
            String wToken = extractToken(EMAIL_CHANGE_LINK,
                    awaitMessageFor(emailW, "Confirm your new e-mail address").at("/HTML").asText());

            // Manager re-issues temporary password before first login -> pending_email stays.
            assertThat(exchange(HttpMethod.POST, "/api/v1/workspaces/" + wsId + "/members/" + s5Id + "/reset-password",
                    bossJwt, Map.of("temporary_password", "Temp-Pass-2!")).getStatusCode())
                    .isEqualTo(HttpStatus.NO_CONTENT);
            assertThat(owner.queryForObject("SELECT pending_email FROM users WHERE id = ?", String.class, s5Id))
                    .isEqualTo(emailW);

            // Staff signs in and performs the forced first password change -> pending_email stays.
            String restrictedJwt = login("staff5-" + suffix, "Temp-Pass-2!").getBody().at("/data/token").asText();
            ResponseEntity<JsonNode> changed = exchange(HttpMethod.PUT, "/api/v1/auth/password", restrictedJwt,
                    Map.of("current_password", "Temp-Pass-2!", "new_password", "Staff5-Own-3!"));
            assertThat(changed.getStatusCode()).isEqualTo(HttpStatus.OK);
            String staff5Jwt = changed.getBody().at("/data/token").asText();
            assertThat(owner.queryForObject("SELECT pending_email FROM users WHERE id = ?", String.class, s5Id))
                    .isEqualTo(emailW);
            assertThat(get("/api/v1/auth/profile", staff5Jwt).getBody().at("/data/email_pending").asText())
                    .isEqualTo(emailW);

            // Confirming makes the address verified (and sends no old-address notice since users.email was NULL).
            assertThat(exchange(HttpMethod.POST, "/api/v1/auth/email/change/confirm", null, Map.of("token", wToken))
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
            JsonNode profileAfter = get("/api/v1/auth/profile", staff5Jwt).getBody().at("/data");
            assertThat(profileAfter.at("/email").asText()).isEqualTo(emailW);
            assertThat(profileAfter.at("/email_verified").asBoolean()).isTrue();
            assertThat(profileAfter.at("/email_pending").isNull()).isTrue();
        } finally {
            for (Long staffId : staffIds) {
                owner.update("UPDATE users SET managed_by_workspace_id = NULL WHERE id = ?", staffId);
                createdUsers.add(staffId);
            }
        }
    }

    @Test
    void staffMailLimitStopsOnSixthStaffAccountInADayWithoutAffectingOwnResetMail() throws Exception {
        String suffix = shortId();
        long bossId = createActivatedUser("limboss-" + suffix, "limboss." + suffix + "@corp.test",
                "Boss-Pass-1!", "en", null, true);
        String bossJwt = tokenForUser(bossId);
        ProvisionedWorkspace company = provisionWorkspace(bossId, "limboss-" + suffix, WorkspaceType.COMPANY,
                "LimitCo " + suffix);
        long wsId = company.workspaceId();

        // An independent verified account owns targetEmail so its own password reset mail can go out.
        String targetEmail = "target.lim." + suffix + "@example.test";
        createActivatedUser("limowner-" + suffix, targetEmail, "Owner-Pass-1!", "en", null, true);

        List<Long> staffIds = new ArrayList<>();
        try {
            // The first 5 staff accounts with targetEmail in a day spend the daily invitation address cap (5/day).
            for (int i = 1; i <= 5; i++) {
                clearMailpit();
                ResponseEntity<JsonNode> created = createStaff(wsId, bossJwt,
                        "stflim" + i + "-" + suffix, targetEmail, "Temp-Pass-1!");
                assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
                staffIds.add(created.getBody().at("/data/user_id").asLong());
                assertThat(created.getBody().at("/data/pending_email").asText()).isEqualTo(targetEmail);
                awaitMessageFor(targetEmail, "Confirm your new e-mail address");
            }

            // The 6th staff account with targetEmail in the same day is still created with pending_email,
            // but sends NO confirmation mail (and issues no EMAIL_CHANGE token).
            clearMailpit();
            ResponseEntity<JsonNode> sixth = createStaff(wsId, bossJwt,
                    "stflim6-" + suffix, targetEmail, "Temp-Pass-1!");
            assertThat(sixth.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            long sixthId = sixth.getBody().at("/data/user_id").asLong();
            staffIds.add(sixthId);
            assertThat(sixth.getBody().at("/data/email").isNull()).isTrue();
            assertThat(sixth.getBody().at("/data/pending_email").asText()).isEqualTo(targetEmail);
            assertThat(owner.queryForObject(
                    "SELECT count(*) FROM auth_tokens WHERE user_id = ? AND type = 'EMAIL_CHANGE'",
                    Long.class, sixthId)).isZero();

            // Because staff creation uses the separate invitation mail budget, the address's own
            // password reset mail still goes out (and waiting for it drains the async mail executor).
            assertThat(exchange(HttpMethod.POST, "/api/v1/auth/forgot-password", null,
                    Map.of("email", targetEmail)).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
            awaitMessageFor(targetEmail, "Reset your password");
            assertThat(listMailpitMessages())
                    .noneMatch(m -> m.at("/Subject").asText().contains("Confirm your new e-mail address"));
        } finally {
            for (Long staffId : staffIds) {
                owner.update("UPDATE users SET managed_by_workspace_id = NULL WHERE id = ?", staffId);
                createdUsers.add(staffId);
            }
        }
    }

    @Test
    void profileEmailProbeIsRateLimitedForBothRegisteredAndUnregisteredAndRespectsReservedUsernames() {
        String suffix = shortId();
        String callerUser = "prb-" + suffix;
        String callerEmail = "prb." + suffix + "@example.test";
        String password = "Probe-Pass-1!";
        createActivatedUser(callerUser, callerEmail, password, "en", null, true);
        String jwt = login(callerEmail, password).getBody().at("/data/token").asText();

        String registeredA = "reg.a." + suffix + "@example.test";
        String registeredB = "reg.b." + suffix + "@example.test";
        String registeredC = "reg.c." + suffix + "@example.test";
        createActivatedUser("rega-" + suffix, registeredA, password, "en", null, true);
        createActivatedUser("regb-" + suffix, registeredB, password, "en", null, true);
        createActivatedUser("regc-" + suffix, registeredC, password, "en", null, true);

        // Per-address limit (3/hr) applies to a registered address just like an unregistered one.
        for (int i = 0; i < 3; i++) {
            ResponseEntity<JsonNode> taken = changeEmail(jwt, callerUser, registeredA, password);
            assertThat(taken.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(taken.getBody().at("/error/code").asText()).isEqualTo("EMAIL_TAKEN");
        }
        ResponseEntity<JsonNode> fourthRegistered = changeEmail(jwt, callerUser, registeredA, password);
        assertThat(fourthRegistered.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(fourthRegistered.getBody().at("/error/code").asText()).isEqualTo("RATE_LIMITED");

        // Per-user budget (5/hr) is spent by both registered and unregistered addresses; both answer 429 afterwards.
        clearRedisAuthState();
        assertThat(changeEmail(jwt, callerUser, registeredA, password).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(changeEmail(jwt, callerUser, registeredB, password).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(changeEmail(jwt, callerUser, registeredC, password).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(changeEmail(jwt, callerUser, "unreg.1." + suffix + "@example.test", password).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(changeEmail(jwt, callerUser, "unreg.2." + suffix + "@example.test", password).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        ResponseEntity<JsonNode> overRegistered = changeEmail(jwt, callerUser, registeredA, password);
        ResponseEntity<JsonNode> overUnregistered = changeEmail(jwt, callerUser, "unreg.3." + suffix + "@example.test", password);
        assertThat(overRegistered.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(overUnregistered.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(overRegistered.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isNotBlank();
        assertThat(overUnregistered.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isNotBlank();

        // A rename on PUT /auth/profile respects UsernameReservationStore (409 USERNAME_TAKEN).
        clearRedisAuthState();
        String reservedName = "rsv-" + suffix;
        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/register", null, Map.of(
                "username", reservedName, "email", registeredA, "password", "Probe-Pass-2!",
                "account_type", "PERSONAL", "workspace_name", "", "locale", "en")).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);

        ResponseEntity<JsonNode> renameToReserved = exchange(HttpMethod.PUT, "/api/v1/auth/profile", jwt,
                Map.of("username", reservedName));
        assertThat(renameToReserved.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(renameToReserved.getBody().at("/error/code").asText()).isEqualTo("USERNAME_TAKEN");
    }

    private ResponseEntity<JsonNode> createStaff(long workspaceId, String actorJwt, String username,
                                                 String email, String temporaryPassword) {
        Map<String, Object> body = new HashMap<>();
        body.put("username", username);
        body.put("email", email);
        body.put("role", "MEMBER");
        body.put("project_roles", List.of());
        body.put("temporary_password", temporaryPassword);
        return exchange(HttpMethod.POST, "/api/v1/workspaces/" + workspaceId + "/staff", actorJwt, body);
    }

    /* ── Helpers ────────────────────────────────────────────── */

    private record PendingChange(String confirmToken, String cancelToken) {
    }

    private ResponseEntity<JsonNode> changeEmail(String jwt, String username, String newEmail, String password) {
        return exchange(HttpMethod.PUT, "/api/v1/auth/profile", jwt,
                Map.of("username", username, "email", newEmail, "current_password", password));
    }

    /** Requests a change and reads both links: confirm (new address) and cancel (old address). */
    private PendingChange requestEmailChange(String jwt, String username, String oldEmail, String newEmail,
                                             String password) throws Exception {
        assertThat(changeEmail(jwt, username, newEmail, password).getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode confirmMail = awaitMessageFor(newEmail, "Confirm your new e-mail address");
        JsonNode notice = awaitMessageFor(oldEmail, "E-mail address change requested");
        String cancelToken = extractToken(CANCEL_LINK, notice.at("/HTML").asText());
        assertThat(extractToken(CANCEL_LINK, notice.at("/Text").asText())).isEqualTo(cancelToken);
        return new PendingChange(extractToken(EMAIL_CHANGE_LINK, confirmMail.at("/HTML").asText()), cancelToken);
    }

    private void assertPendingChangeCancelled(long userId, PendingChange change) {
        assertThat(owner.queryForObject("SELECT pending_email FROM users WHERE id = ?", String.class, userId)).isNull();
        ResponseEntity<JsonNode> confirm = exchange(
                HttpMethod.POST, "/api/v1/auth/email/change/confirm", null, Map.of("token", change.confirmToken()));
        assertThat(confirm.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(confirm.getBody().at("/error/code").asText()).isEqualTo("INVALID_TOKEN");
    }

    private long insertGroup(ProvisionedWorkspace workspace, String fingerprint) {
        return owner.queryForObject("""
                INSERT INTO log_groups (workspace_id, project_id, fingerprint, first_message, severity, count,
                                        first_seen_at, last_seen_at)
                VALUES (?, ?, ?, 'boom', 'ERROR', 1, now(), now()) RETURNING id
                """, Long.class, workspace.workspaceId(), workspace.projectId(), fingerprint + UUID.randomUUID());
    }
}
