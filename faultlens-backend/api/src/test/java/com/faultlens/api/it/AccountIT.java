package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import com.faultlens.api.account.AuthProperties;
import com.faultlens.api.account.AuthTokenService;
import com.faultlens.api.exception.ServiceUnavailableException;
import com.faultlens.api.oauth.GoogleAccountLinker;
import com.faultlens.api.oauth.LinkResult;
import com.faultlens.api.security.RefreshTokenStore;
import com.faultlens.api.workspace.WorkspaceProvisioner;
import com.faultlens.api.workspace.WorkspaceProvisioner.ProvisionedWorkspace;
import com.faultlens.api.workspace.WorkspaceType;
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.ProjectLiveness;
import org.springframework.transaction.support.TransactionTemplate;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;


/**
 * End-to-end integration tests for P11 / Görev 17 account self-service APIs:
 * locale preference, pending e-mail change verification/cancel/race, sign out everywhere,
 * account deletion (password & Google-only, sole-owner guard, sole-member workspace soft delete,
 * anonymization & deleted-user attribution), and passwordless password setup.
 */
class AccountIT extends AbstractAccountIT {
    @Test
    void profileOfAUserWhoNeverChoseALanguageHasNoLocaleUntilOneIsSaved() {
        String suffix = shortId();
        String username = "nol-" + suffix;
        String email = "nol." + suffix + "@example.test";
        String password = "Locale-Pass-1!";
        createActivatedUser(username, email, password, null, null, true);
        String jwt = login(email, password).getBody().at("/data/token").asText();

        ResponseEntity<JsonNode> initial = get("/api/v1/auth/profile", jwt);
        assertThat(initial.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(initial.getBody().at("/data/locale").isNull()).isTrue();

        // A body without a locale leaves "not chosen" alone.
        ResponseEntity<JsonNode> renamed = exchange(HttpMethod.PUT, "/api/v1/auth/profile", jwt,
                Map.of("username", username));
        assertThat(renamed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(renamed.getBody().at("/data/locale").isNull()).isTrue();

        ResponseEntity<JsonNode> saved = exchange(HttpMethod.PUT, "/api/v1/auth/profile", jwt,
                Map.of("locale", "en"));
        assertThat(saved.getBody().at("/data/locale").asText()).isEqualTo("en");
        assertThat(get("/api/v1/auth/profile", jwt).getBody().at("/data/locale").asText()).isEqualTo("en");
    }

    @Test
    void languagePreferenceChangesWithoutPasswordAndDrivesAccountEmails() throws Exception {
        String suffix = shortId();
        String username = "loc-" + suffix;
        String email = "loc." + suffix + "@example.test";
        String password = "Locale-Pass-1!";
        createActivatedUser(username, email, password, "tr", null, true);

        String jwt = login(email, password).getBody().at("/data/token").asText();

        ResponseEntity<JsonNode> initial = get("/api/v1/auth/profile", jwt);
        assertThat(initial.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(initial.getBody().at("/data/locale").asText()).isEqualTo("tr");
        assertThat(initial.getBody().at("/data/has_password").asBoolean()).isTrue();
        assertThat(initial.getBody().at("/data/email_pending").isNull()).isTrue();

        // Invalid locale rejected -> 400 INVALID_LOCALE.
        ResponseEntity<JsonNode> invalid = exchange(HttpMethod.PUT, "/api/v1/auth/profile", jwt,
                Map.of("username", username, "locale", "fr"));
        assertThat(invalid.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(invalid.getBody().at("/error/code").asText()).isEqualTo("INVALID_LOCALE");

        // Blank username rejected -> 400 INVALID_USERNAME.
        ResponseEntity<JsonNode> blankUsername = exchange(HttpMethod.PUT, "/api/v1/auth/profile", jwt,
                Map.of("username", "   ", "locale", "en"));
        assertThat(blankUsername.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(blankUsername.getBody().at("/error/code").asText()).isEqualTo("INVALID_USERNAME");

        // Switch locale tr -> en with a locale-only body (username omitted) and without a password.
        ResponseEntity<JsonNode> updated = exchange(HttpMethod.PUT, "/api/v1/auth/profile", jwt,
                Map.of("locale", "en"));
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody().at("/data/username").asText()).isEqualTo(username);
        assertThat(updated.getBody().at("/data/locale").asText()).isEqualTo("en");
        assertThat(updated.getBody().at("/data/email").asText()).isEqualTo(email);

        // Subsequent account e-mails arrive in English.
        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/forgot-password", null, Map.of("email", email))
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        JsonNode mail = awaitMessageFor(email, "Reset your password");
        assertThat(mail.at("/HTML").asText()).contains("lang=\"en\"");
    }

    @Test
    void emailChangeKeepsOldAddressWorkingUntilConfirmedThenSwapsAndVerifies() throws Exception {
        String suffix = shortId();
        String username = "echg-" + suffix;
        String oldEmail = "old." + suffix + "@example.test";
        String newEmail = "new." + suffix + "@example.test";
        String password = "Change-Pass-1!";
        long userId = createActivatedUser(username, oldEmail, password, "en", null, true);
        String jwt = login(oldEmail, password).getBody().at("/data/token").asText();

        // Request change old -> new.
        ResponseEntity<JsonNode> req = exchange(HttpMethod.PUT, "/api/v1/auth/profile", jwt,
                Map.of("username", username, "email", newEmail, "current_password", password));
        assertThat(req.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(req.getBody().at("/data/email").asText()).isEqualTo(oldEmail);
        assertThat(req.getBody().at("/data/email_verified").asBoolean()).isTrue();
        assertThat(req.getBody().at("/data/email_pending").asText()).isEqualTo(newEmail);

        // Old address receives "change requested" notice; new address receives confirmation link.
        JsonNode oldNotice = awaitMessageFor(oldEmail, "E-mail address change requested");
        assertThat(oldNotice.at("/HTML").asText()).contains("n***@e***.test");
        JsonNode confirmMail = awaitMessageFor(newEmail, "Confirm your new e-mail address");
        String changeToken = extractToken(EMAIL_CHANGE_LINK, confirmMail.at("/HTML").asText());
        assertThat(extractToken(EMAIL_CHANGE_LINK, confirmMail.at("/Text").asText())).isEqualTo(changeToken);

        // While pending: old address still works for login AND password reset; new address does NOT sign in yet.
        assertThat(login(oldEmail, password).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(login(newEmail, password).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        clearMailpit();
        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/forgot-password", null, Map.of("email", oldEmail))
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        JsonNode resetMail = awaitMessageFor(oldEmail, "Reset your password");
        String openResetToken = extractToken(RESET_LINK, resetMail.at("/HTML").asText());
        clearMailpit();

        // Confirm e-mail change (public endpoint) -> swaps, verifies, burns open reset token, notifies old address.
        ResponseEntity<JsonNode> confirmed = exchange(
                HttpMethod.POST, "/api/v1/auth/email/change/confirm", null, Map.of("token", changeToken));
        assertThat(confirmed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(confirmed.getBody().at("/data/status").asText()).isEqualTo("EMAIL_CHANGED");

        ResponseEntity<JsonNode> profileAfter = get("/api/v1/auth/profile", jwt);
        assertThat(profileAfter.getBody().at("/data/email").asText()).isEqualTo(newEmail);
        assertThat(profileAfter.getBody().at("/data/email_verified").asBoolean()).isTrue();
        assertThat(profileAfter.getBody().at("/data/email_pending").isNull()).isTrue();

        // New address works for login; old address no longer works; open reset token was burned.
        assertThat(login(newEmail, password).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(login(oldEmail, password).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        ResponseEntity<JsonNode> burnedReset = exchange(HttpMethod.POST, "/api/v1/auth/reset-password", null,
                Map.of("token", openResetToken, "new_password", "Should-Not-Work-1!"));
        assertThat(burnedReset.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(burnedReset.getBody().at("/error/code").asText()).isEqualTo("INVALID_TOKEN");

        // Old address receives "your e-mail was changed" notice.
        JsonNode changedNotice = awaitMessageFor(oldEmail, "Your e-mail address was changed");
        assertThat(changedNotice.at("/HTML").asText()).contains("n***@e***.test");

        // Token is single-use: replaying it fails.
        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/email/change/confirm", null, Map.of("token", changeToken))
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(owner.queryForObject("SELECT pending_email FROM users WHERE id = ?", String.class, userId)).isNull();
    }

    @Test
    void emailChangeCanBeReplacedCancelledAndDetectsTakenMeanwhile() throws Exception {
        String suffix = shortId();
        String username = "ecnc-" + suffix;
        String oldEmail = "base." + suffix + "@example.test";
        String firstNew = "first." + suffix + "@example.test";
        String secondNew = "second." + suffix + "@example.test";
        String thirdNew = "third." + suffix + "@example.test";
        String password = "Cancel-Pass-1!";
        long userId = createActivatedUser(username, oldEmail, password, "en", null, true);
        String jwt = login(oldEmail, password).getBody().at("/data/token").asText();

        // 1. Request first pending change, then replace it with a second one -> first token burned.
        assertThat(exchange(HttpMethod.PUT, "/api/v1/auth/profile", jwt,
                Map.of("username", username, "email", firstNew, "current_password", password)).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        String firstToken = extractToken(EMAIL_CHANGE_LINK,
                awaitMessageFor(firstNew, "Confirm your new e-mail address").at("/HTML").asText());
        clearMailpit();

        assertThat(exchange(HttpMethod.PUT, "/api/v1/auth/profile", jwt,
                Map.of("username", username, "email", secondNew, "current_password", password)).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        String secondToken = extractToken(EMAIL_CHANGE_LINK,
                awaitMessageFor(secondNew, "Confirm your new e-mail address").at("/HTML").asText());

        ResponseEntity<JsonNode> firstTry = exchange(
                HttpMethod.POST, "/api/v1/auth/email/change/confirm", null, Map.of("token", firstToken));
        assertThat(firstTry.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(firstTry.getBody().at("/error/code").asText()).isEqualTo("INVALID_TOKEN");

        // 2. Cancel pending change -> 204, pending cleared, second token burned.
        ResponseEntity<JsonNode> cancelled = exchange(HttpMethod.DELETE, "/api/v1/auth/email/pending", jwt, null);
        assertThat(cancelled.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(get("/api/v1/auth/profile", jwt).getBody().at("/data/email_pending").isNull()).isTrue();
        ResponseEntity<JsonNode> cancelledConfirm = exchange(
                HttpMethod.POST, "/api/v1/auth/email/change/confirm", null, Map.of("token", secondToken));
        assertThat(cancelledConfirm.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(cancelledConfirm.getBody().at("/error/code").asText()).isEqualTo("INVALID_TOKEN");

        // 3. Pending address does NOT reserve it; if another user claims it meanwhile -> 409 EMAIL_TAKEN and pending cleared.
        clearMailpit();
        assertThat(exchange(HttpMethod.PUT, "/api/v1/auth/profile", jwt,
                Map.of("username", username, "email", thirdNew, "current_password", password)).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        String thirdToken = extractToken(EMAIL_CHANGE_LINK,
                awaitMessageFor(thirdNew, "Confirm your new e-mail address").at("/HTML").asText());

        createActivatedUser("other-" + suffix, thirdNew, "Other-Pass-1!", "en", null, true);

        ResponseEntity<JsonNode> takenResp = exchange(
                HttpMethod.POST, "/api/v1/auth/email/change/confirm", null, Map.of("token", thirdToken));
        assertThat(takenResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(takenResp.getBody().at("/error/code").asText()).isEqualTo("EMAIL_TAKEN");
        assertThat(owner.queryForObject("SELECT pending_email FROM users WHERE id = ?", String.class, userId)).isNull();
        assertThat(owner.queryForObject("SELECT email FROM users WHERE id = ?", String.class, userId))
                .isEqualTo(oldEmail);
    }

    @Test
    void revokeAllSessionsKillsCurrentAndOtherRefreshCookiesAndFailsClosedOnRedisOutage() {
        String suffix = shortId();
        String email = "rev." + suffix + "@example.test";
        String password = "Revoke-Pass-1!";
        long userId = createActivatedUser("rev-" + suffix, email, password, "en", null, true);

        ResponseEntity<JsonNode> session1 = login(email, password);
        ResponseEntity<JsonNode> session2 = login(email, password);
        String jwt1 = session1.getBody().at("/data/token").asText();
        String cookie1 = extractRefreshCookie(session1);
        String cookie2 = extractRefreshCookie(session2);
        assertThat(cookie1).isNotBlank();
        assertThat(cookie2).isNotBlank();

        // Revoke all -> 204 and clears refresh + OAuth cookies.
        ResponseEntity<JsonNode> revoked = exchange(HttpMethod.POST, "/api/v1/auth/sessions/revoke-all", jwt1, null);
        assertThat(revoked.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        List<String> setCookies = revoked.getHeaders().get(HttpHeaders.SET_COOKIE);
        assertThat(setCookies).anyMatch(c -> c.startsWith("faultlens_refresh=") && c.contains("Max-Age=0"));
        assertThat(setCookies).anyMatch(c -> c.startsWith("fl_oauth_link=") && c.contains("Max-Age=0"));
        assertThat(setCookies).anyMatch(c -> c.startsWith("fl_oauth_state=") && c.contains("Max-Age=0"));

        // Both the current session's refresh cookie AND the other session's refresh cookie are rejected.
        assertThat(postRefresh(cookie1).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(postRefresh(cookie2).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // Redis outage -> 503 SERVICE_UNAVAILABLE.
        doThrow(new ServiceUnavailableException("Redis unavailable", "SERVICE_UNAVAILABLE"))
                .when(refreshTokenStore).revokeAllStrict(userId);
        ResponseEntity<JsonNode> redisDown = exchange(HttpMethod.POST, "/api/v1/auth/sessions/revoke-all", jwt1, null);
        assertThat(redisDown.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(redisDown.getBody().at("/error/code").asText()).isEqualTo("SERVICE_UNAVAILABLE");
    }

    @Test
    void deleteWithWrongPasswordReturns401AndLeavesAccountUntouched() {
        String suffix = shortId();
        String username = "delwp-" + suffix;
        String email = "delwp." + suffix + "@example.test";
        String password = "Delete-Pass-1!";
        long userId = createActivatedUser(username, email, password, "en", null, true);
        String jwt = login(email, password).getBody().at("/data/token").asText();

        ResponseEntity<JsonNode> wrong = exchange(HttpMethod.POST, "/api/v1/account/delete", jwt,
                Map.of("password", "Definitely-Wrong-1!"));
        assertThat(wrong.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(wrong.getBody().at("/error/code").asText()).isEqualTo("INVALID_CREDENTIALS");

        assertThat(owner.queryForObject("SELECT deleted_at FROM users WHERE id = ?", Object.class, userId)).isNull();
        assertThat(owner.queryForObject("SELECT email FROM users WHERE id = ?", String.class, userId)).isEqualTo(email);
        assertThat(login(email, password).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void deleteWithPasswordAnonymizesSoftDeletesSoleWorkspaceAndPreservesCommentsAsDeletedAuthor() throws Exception {
        String suffix = shortId();
        String username = "delok-" + suffix;
        String email = "delok." + suffix + "@example.test";
        String password = "Delete-Ok-1!";
        long userId = createActivatedUser(username, email, password, "en", null, true);

        // Sole-member personal workspace (must be soft-deleted together with the account).
        ProvisionedWorkspace soleWs = provisionWorkspace(userId, username, WorkspaceType.PERSONAL, "Sole " + suffix);
        long soleWsId = soleWs.workspaceId();
        long soleProjectId = soleWs.projectId();

        // Shared workspace where another user is OWNER and deleting user is MEMBER (must stay live).
        long colleagueId = createActivatedUser("col-" + suffix, "col." + suffix + "@example.test", "Col-Pass-1!", "en", null, true);
        ProvisionedWorkspace sharedWs = provisionWorkspace(colleagueId, "col-" + suffix, WorkspaceType.COMPANY, "Shared " + suffix);
        long sharedWsId = sharedWs.workspaceId();
        long sharedProjectId = sharedWs.projectId();
        owner.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, 'MEMBER')", sharedWsId, userId);
        owner.update("INSERT INTO project_members (project_id, user_id, role) VALUES (?, ?, 'EDITOR')", sharedProjectId, userId);

        // Seed notification settings and an API key in the sole workspace.
        owner.update("INSERT INTO notification_settings (user_id, email_enabled) VALUES (?, true)", userId);
        ResponseEntity<JsonNode> loginResp = login(email, password);
        String jwt = loginResp.getBody().at("/data/token").asText();
        String refreshCookie = extractRefreshCookie(loginResp);

        ResponseEntity<JsonNode> createdKey = exchangeInProject(soleProjectId, HttpMethod.POST, "/api/v1/api-keys", jwt,
                Map.of("name", "sole-key", "scopes", List.of("alarms:read")));
        assertThat(createdKey.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String apiKeyToken = createdKey.getBody().at("/data/token").asText();

        // Seed a log group in the shared project, assign to deleting user, and let deleting user post a comment.
        long sharedGroupId = owner.queryForObject(
                "INSERT INTO log_groups (workspace_id, project_id, fingerprint, first_message, severity, count, first_seen_at, last_seen_at) "
                        + "VALUES (?, ?, ?, 'shared boom', 'ERROR', 1, now(), now()) RETURNING id",
                Long.class, sharedWsId, sharedProjectId, "fp-" + suffix);
        assertThat(exchangeInProject(sharedProjectId, HttpMethod.PUT, "/api/v1/logs/groups/" + sharedGroupId + "/assignee",
                jwt, Map.of("assignee", username)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(exchangeInProject(sharedProjectId, HttpMethod.POST, "/api/v1/logs/groups/" + sharedGroupId + "/comments",
                jwt, Map.of("body", "Investigating this issue")).getStatusCode()).isEqualTo(HttpStatus.CREATED);

        // Delete account with valid password -> 204 and clears cookies.
        ResponseEntity<JsonNode> deleted = exchange(HttpMethod.POST, "/api/v1/account/delete", jwt,
                Map.of("password", password));
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        List<String> setCookies = deleted.getHeaders().get(HttpHeaders.SET_COOKIE);
        assertThat(setCookies).anyMatch(c -> c.startsWith("faultlens_refresh=") && c.contains("Max-Age=0"));
        assertThat(setCookies).anyMatch(c -> c.startsWith("fl_oauth_link=") && c.contains("Max-Age=0"));
        assertThat(setCookies).anyMatch(c -> c.startsWith("fl_oauth_state=") && c.contains("Max-Age=0"));

        // User row is anonymized in place (not hard-deleted).
        Map<String, Object> row = owner.queryForMap(
                "SELECT username, email, pending_email, password, platform_admin, deleted_at FROM users WHERE id = ?",
                userId);
        assertThat(row.get("username")).isEqualTo("deleted-" + userId);
        assertThat(row.get("email")).isNull();
        assertThat(row.get("pending_email")).isNull();
        assertThat(row.get("password")).isNull();
        assertThat(row.get("platform_admin")).isEqualTo(false);
        assertThat(row.get("deleted_at")).isNotNull();

        assertThat(owner.queryForObject("SELECT count(*) FROM user_identities WHERE user_id = ?", Long.class, userId)).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM auth_tokens WHERE user_id = ?", Long.class, userId)).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM workspace_members WHERE user_id = ?", Long.class, userId)).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM project_members WHERE user_id = ?", Long.class, userId)).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM notification_settings WHERE user_id = ?", Long.class, userId)).isZero();

        // Deleted user can never log in or refresh.
        assertThat(login(email, password).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(login("deleted-" + userId, password).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(postRefresh(refreshCookie).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // Sole-member workspace was soft-deleted and its project is unreachable everywhere (404 PROJECT_NOT_FOUND, API key 401, ProjectLiveness 404).
        assertThat(owner.queryForObject("SELECT deleted_at FROM workspaces WHERE id = ?", Object.class, soleWsId)).isNotNull();
        // A membership that outlives the soft delete must not reach it either (the tenant filter, not the
        // missing membership, refuses it).
        owner.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, 'MEMBER')", soleWsId, colleagueId);
        owner.update("INSERT INTO project_members (project_id, user_id, role) VALUES (?, ?, 'VIEWER')", soleProjectId, colleagueId);
        String colleagueJwt = login("col." + suffix + "@example.test", "Col-Pass-1!").getBody().at("/data/token").asText();
        ResponseEntity<JsonNode> unreachable = exchangeInProject(soleProjectId, HttpMethod.GET, "/api/v1/alarms", colleagueJwt, null);
        assertThat(unreachable.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(unreachable.getBody().at("/error/code").asText()).isEqualTo("PROJECT_NOT_FOUND");
        ResponseEntity<JsonNode> workspaces = get("/api/v1/workspaces", colleagueJwt);
        assertThat(workspaces.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Long> listed = new ArrayList<>();
        workspaces.getBody().at("/data").forEach(ws -> listed.add(ws.at("/id").asLong()));
        assertThat(listed).contains(sharedWsId).doesNotContain(soleWsId);

        HttpHeaders keyHeaders = new HttpHeaders();
        keyHeaders.set("X-API-Key", apiKeyToken);
        ResponseEntity<JsonNode> keyResp = rest.exchange("/api/v1/alarms", HttpMethod.GET, new HttpEntity<>(keyHeaders), JsonNode.class);
        assertThat(keyResp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        assertThatThrownBy(() -> projectLiveness.requireLive(soleProjectId))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasFieldOrPropertyWithValue("errorCode", "PROJECT_NOT_FOUND");

        // Shared workspace stays live; comments, events, and group assignee expose deleted author/assignee flags with null username.
        assertThat(owner.queryForObject("SELECT deleted_at FROM workspaces WHERE id = ?", Object.class, sharedWsId)).isNull();
        ResponseEntity<JsonNode> comments = exchangeInProject(sharedProjectId, HttpMethod.GET,
                "/api/v1/logs/groups/" + sharedGroupId + "/comments", colleagueJwt, null);
        assertThat(comments.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(comments.getBody().at("/data/0/body").asText()).isEqualTo("Investigating this issue");
        assertThat(comments.getBody().at("/data/0/author").isNull()).isTrue();
        assertThat(comments.getBody().at("/data/0/author_deleted").asBoolean()).isTrue();

        ResponseEntity<JsonNode> groupResp = exchangeInProject(sharedProjectId, HttpMethod.GET,
                "/api/v1/logs/groups/" + sharedGroupId, colleagueJwt, null);
        assertThat(groupResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(groupResp.getBody().at("/data/assignee").isNull()).isTrue();
        assertThat(groupResp.getBody().at("/data/assignee_deleted").asBoolean()).isTrue();

        ResponseEntity<JsonNode> eventsResp = exchangeInProject(sharedProjectId, HttpMethod.GET,
                "/api/v1/logs/groups/" + sharedGroupId + "/events", colleagueJwt, null);
        assertThat(eventsResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(eventsResp.getBody().at("/data/0/actor").isNull()).isTrue();
        assertThat(eventsResp.getBody().at("/data/0/actor_deleted").asBoolean()).isTrue();

        // "Your account was deleted" mail arrives at former address.
        JsonNode deletedMail = awaitMessageFor(email, "Your account was deleted");
        assertThat(deletedMail.at("/HTML").asText()).contains(username);
    }

    @Test
    void deleteIsBlockedByOwnershipTransferRequiredAndRefusedForManagedAccounts() {
        String suffix = shortId();
        String ownerUser = "own-" + suffix;
        String ownerEmail = "own." + suffix + "@example.test";
        String password = "Owner-Pass-1!";
        long ownerId = createActivatedUser(ownerUser, ownerEmail, password, "en", null, true);
        long otherId = createActivatedUser("mem-" + suffix, "mem." + suffix + "@example.test", "Mem-Pass-1!", "en", null, true);

        ProvisionedWorkspace teamWs = provisionWorkspace(ownerId, ownerUser, WorkspaceType.COMPANY, "Team Alpha " + suffix);
        long teamWsId = teamWs.workspaceId();
        String teamSlug = teamWs.slug();
        owner.update("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, 'MEMBER')", teamWsId, otherId);

        String ownerJwt = login(ownerEmail, password).getBody().at("/data/token").asText();
        ResponseEntity<JsonNode> blocked = exchange(HttpMethod.POST, "/api/v1/account/delete", ownerJwt,
                Map.of("password", password));
        assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(blocked.getBody().at("/error/code").asText()).isEqualTo("OWNERSHIP_TRANSFER_REQUIRED");
        assertThat(blocked.getBody().at("/error/details/0").asText()).isEqualTo(teamSlug);
        assertThat(blocked.getBody().at("/error/workspaces/0/slug").asText()).isEqualTo(teamSlug);
        assertThat(blocked.getBody().at("/error/workspaces/0/name").asText()).isEqualTo("Team Alpha " + suffix);
        assertThat(owner.queryForObject("SELECT deleted_at FROM users WHERE id = ?", Object.class, ownerId)).isNull();

        // Managed account -> 403 ACCOUNT_MANAGED.
        String managedEmail = "mng." + suffix + "@example.test";
        createActivatedUser("mng-" + suffix, managedEmail, "Mng-Pass-1!", "en", 1L, true);
        String managedJwt = login(managedEmail, "Mng-Pass-1!").getBody().at("/data/token").asText();
        ResponseEntity<JsonNode> managedResp = exchange(HttpMethod.POST, "/api/v1/account/delete", managedJwt,
                Map.of("password", "Mng-Pass-1!"));
        assertThat(managedResp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(managedResp.getBody().at("/error/code").asText()).isEqualTo("ACCOUNT_MANAGED");
    }

    @Test
    void googleOnlyAccountDeletionViaMailpitAnonymizesAndDisconnectsGoogleIdentity() throws Exception {
        String suffix = shortId();
        String sub = "google-sub-del-" + suffix;
        String email = "gdel." + suffix + "@gmail.com";

        // Provision a real Google-only (passwordless) account via GoogleAccountLinker.
        LinkResult created = googleAccountLinker.resolve(fakeOidcUser(sub, email, "en"));
        assertThat(created.outcome()).isEqualTo(LinkResult.Outcome.CREATED);
        long googleUserId = created.userId();
        createdUsers.add(googleUserId);
        long googleWsId = owner.queryForObject(
                "SELECT workspace_id FROM workspace_members WHERE user_id = ?", Long.class, googleUserId);
        createdWorkspaces.add(googleWsId);

        String googleJwt = tokenForUser(googleUserId);

        // Passwordless account cannot change e-mail directly -> 409 PASSWORD_REQUIRED.
        String googleUsername = owner.queryForObject("SELECT username FROM users WHERE id = ?", String.class, googleUserId);
        ResponseEntity<JsonNode> emailChangeBlocked = exchange(HttpMethod.PUT, "/api/v1/auth/profile", googleJwt,
                Map.of("username", googleUsername, "email", "other." + suffix + "@example.test"));
        assertThat(emailChangeBlocked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(emailChangeBlocked.getBody().at("/error/code").asText()).isEqualTo("PASSWORD_REQUIRED");

        // Request deletion (no password) -> 202 + confirmation link in Mailpit.
        ResponseEntity<JsonNode> delReq = exchange(HttpMethod.POST, "/api/v1/account/delete", googleJwt, null);
        assertThat(delReq.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(delReq.getBody().at("/data/status").asText()).isEqualTo("DELETION_CONFIRMATION_SENT");
        assertThat(owner.queryForObject("SELECT deleted_at FROM users WHERE id = ?", Object.class, googleUserId)).isNull();

        JsonNode confirmMail = awaitMessageFor(email, "Confirm account deletion");
        String deleteToken = extractToken(DELETE_LINK, confirmMail.at("/HTML").asText());
        assertThat(extractToken(DELETE_LINK, confirmMail.at("/Text").asText())).isEqualTo(deleteToken);
        clearMailpit();

        // Confirm deletion (public endpoint) -> 204, user anonymized, identity deleted, "account deleted" mail sent.
        ResponseEntity<JsonNode> confirmed = exchange(
                HttpMethod.POST, "/api/v1/account/delete/confirm", null, Map.of("token", deleteToken));
        assertThat(confirmed.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        assertThat(owner.queryForObject("SELECT deleted_at FROM users WHERE id = ?", Object.class, googleUserId)).isNotNull();
        assertThat(owner.queryForObject("SELECT username FROM users WHERE id = ?", String.class, googleUserId))
                .isEqualTo("deleted-" + googleUserId);
        assertThat(owner.queryForObject("SELECT count(*) FROM user_identities WHERE user_id = ?", Long.class, googleUserId))
                .isZero();
        awaitMessageFor(email, "Your account was deleted");

        // Replaying the token fails (single use).
        assertThat(exchange(HttpMethod.POST, "/api/v1/account/delete/confirm", null, Map.of("token", deleteToken))
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // Google sign-in for that sub no longer reaches the deleted account:
        // with registration disabled -> REGISTRATION_DISABLED; with registration enabled -> creates a NEW account.
        authProperties.setRegistrationEnabled(false);
        LinkResult whenDisabled = googleAccountLinker.resolve(fakeOidcUser(sub, email, "en"));
        assertThat(whenDisabled.outcome()).isEqualTo(LinkResult.Outcome.REGISTRATION_DISABLED);

        authProperties.setRegistrationEnabled(true);
        LinkResult whenEnabled = googleAccountLinker.resolve(fakeOidcUser(sub, email, "en"));
        assertThat(whenEnabled.outcome()).isEqualTo(LinkResult.Outcome.CREATED);
        assertThat(whenEnabled.userId()).isNotEqualTo(googleUserId);
        createdUsers.add(whenEnabled.userId());
        long newWsId = owner.queryForObject(
                "SELECT workspace_id FROM workspace_members WHERE user_id = ?", Long.class, whenEnabled.userId());
        createdWorkspaces.add(newWsId);
    }

    @Test
    void passwordSetupForPasswordlessAccountWorksAndRejectsAccountsWithPassword() throws Exception {
        String suffix = shortId();
        String gUser = "gset-" + suffix;
        String gEmail = "gset." + suffix + "@gmail.com";
        long gId = createActivatedUser(gUser, gEmail, null, "en", null, true);
        String gJwt = tokenForUser(gId);

        // Passwordless account requests password setup -> 202 + set-password mail with reset link.
        ResponseEntity<JsonNode> setup = exchange(HttpMethod.POST, "/api/v1/auth/password/setup", gJwt, null);
        assertThat(setup.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(setup.getBody().at("/data/status").asText()).isEqualTo("PASSWORD_SETUP_SENT");

        JsonNode mail = awaitMessageFor(gEmail, "Set your password");
        String resetToken = extractToken(RESET_LINK, mail.at("/HTML").asText());
        assertThat(extractToken(RESET_LINK, mail.at("/Text").asText())).isEqualTo(resetToken);

        // Complete setup via existing POST /auth/reset-password.
        String chosenPassword = "Brand-New-Setup-1!";
        ResponseEntity<JsonNode> completed = exchange(HttpMethod.POST, "/api/v1/auth/reset-password", null,
                Map.of("token", resetToken, "new_password", chosenPassword));
        assertThat(completed.getStatusCode()).isEqualTo(HttpStatus.OK);

        // User can now log in with password, profile reports has_password=true, and /password/setup returns 409 PASSWORD_ALREADY_SET.
        ResponseEntity<JsonNode> loggedIn = login(gEmail, chosenPassword);
        assertThat(loggedIn.getStatusCode()).isEqualTo(HttpStatus.OK);
        String newJwt = loggedIn.getBody().at("/data/token").asText();
        assertThat(get("/api/v1/auth/profile", newJwt).getBody().at("/data/has_password").asBoolean()).isTrue();

        ResponseEntity<JsonNode> alreadySet = exchange(HttpMethod.POST, "/api/v1/auth/password/setup", newJwt, null);
        assertThat(alreadySet.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(alreadySet.getBody().at("/error/code").asText()).isEqualTo("PASSWORD_ALREADY_SET");
    }
}
