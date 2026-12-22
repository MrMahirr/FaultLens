package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.faultlens.api.account.AuthProperties;
import com.faultlens.api.account.AuthTokenService;
import com.faultlens.api.account.RegistrationService;
import com.faultlens.api.account.UnverifiedAccountCleanupJob;
import com.faultlens.api.account.UsernameReservationStore;
import com.faultlens.api.mail.AccountMailer;
import com.faultlens.api.workspace.WorkspaceProvisioner;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;

/**
 * Self-service registration, password-gated e-mail verification, pre-hijack defence, username
 * reservation anti-enumeration, IPv4/IPv6 rate limits, proxy IP trust, concurrency safety,
 * 48h unverified cleanup, and atomic workspace+project provisioning (P11 / 13).
 */
class RegistrationIT extends AbstractIntegrationTest {
    @MockitoSpyBean
    private AccountMailer mailer;

    @MockitoSpyBean
    private WorkspaceProvisioner workspaceProvisioner;

    @Autowired
    private AuthProperties authProperties;

    @Autowired
    private UnverifiedAccountCleanupJob cleanupJob;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private UsernameReservationStore reservations;

    private final JdbcTemplate owner = ownerJdbc();
    private final List<Long> createdUsers = new ArrayList<>();
    private final List<Long> createdWorkspaces = new ArrayList<>();

    private boolean originalRegistrationEnabled;
    private boolean originalPasswordResetEnabled;
    private List<String> originalTrustedProxies;

    @BeforeEach
    void setUp() {
        originalRegistrationEnabled = authProperties.isRegistrationEnabled();
        originalPasswordResetEnabled = authProperties.isPasswordResetEnabled();
        originalTrustedProxies = List.copyOf(authProperties.getTrustedProxies());
        authProperties.setRegistrationEnabled(true);
        authProperties.setPasswordResetEnabled(true);
        authProperties.setTrustedProxies(List.of());
        clearRedisAuthState();
        reset(mailer);
        doReturn(true).when(mailer).isConfigured();
        reset(workspaceProvisioner);
    }

    @AfterEach
    void cleanUp() {
        authProperties.setRegistrationEnabled(originalRegistrationEnabled);
        authProperties.setPasswordResetEnabled(originalPasswordResetEnabled);
        authProperties.setTrustedProxies(originalTrustedProxies);
        clearRedisAuthState();
        reset(mailer);
        reset(workspaceProvisioner);
        createdWorkspaces.forEach(id -> owner.update("DELETE FROM workspaces WHERE id = ?", id));
        createdWorkspaces.clear();
        createdUsers.forEach(id -> owner.update("DELETE FROM users WHERE id = ?", id));
        createdUsers.clear();
    }

    @Test
    void registeringWithoutALanguageStoresNoneSoTheInstanceLanguageApplies() {
        String suffix = shortId();
        String username = "reg-nl-" + suffix;
        String email = "reg.nl." + suffix + "@example.test";

        ResponseEntity<JsonNode> registered = postRegister(username, email, "Strong-Pass-1!",
                "PERSONAL", username, null, null);
        assertThat(registered.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        long userId = trackUserByUsername(username);
        assertThat(owner.queryForObject("SELECT locale FROM users WHERE id = ?", String.class, userId)).isNull();
        verify(mailer).sendVerification(eq(email), eq(username), any(), isNull());
    }

    @Test
    void happyPathRegistersVerifiesCreatesWorkspaceAndGenelProjectAndSignsIn() {
        String suffix = shortId();
        String username = "reg-" + suffix;
        String email = "reg." + suffix + "@example.test";

        ResponseEntity<JsonNode> config = get("/api/v1/auth/config", null);
        assertThat(config.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(config.getBody().at("/data/registration_enabled").asBoolean()).isTrue();
        assertThat(config.getBody().at("/data/google_enabled").asBoolean()).isFalse();
        assertThat(config.getBody().at("/data/password_reset_enabled").asBoolean()).isTrue();
        assertThat(config.getBody().at("/data/workspace_restore_days").asInt()).isEqualTo(30);

        ResponseEntity<JsonNode> registered = postRegister(username, email, "Strong-Pass-1!",
                "COMPANY", "Acme " + suffix, "en", null);
        assertThat(registered.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(registered.getBody().at("/data/status").asText()).isEqualTo("VERIFICATION_SENT");

        long userId = trackUserByUsername(username);
        Map<String, Object> userRow = owner.queryForMap(
                "SELECT activated_at, email_verified_at, locale, managed_by_workspace_id, platform_admin, role "
                        + "FROM users WHERE id = ?", userId);
        assertThat(userRow.get("activated_at")).isNull();
        assertThat(userRow.get("email_verified_at")).isNull();
        assertThat(userRow.get("locale")).isEqualTo("en");
        assertThat(userRow.get("managed_by_workspace_id")).isNull();
        assertThat(userRow.get("platform_admin")).isEqualTo(false);
        assertThat(userRow.get("role")).isEqualTo("VIEWER");

        ArgumentCaptor<String> tokenCaptor = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendVerification(eq(email), eq(username), tokenCaptor.capture(), eq("en"));
        String rawToken = tokenCaptor.getValue();
        assertThat(rawToken).hasSizeGreaterThanOrEqualTo(40);

        // Only the SHA-256 hash is stored in auth_tokens, never the raw token.
        String storedHash = owner.queryForObject(
                "SELECT token_hash FROM auth_tokens WHERE user_id = ? AND type = 'EMAIL_VERIFY'",
                String.class, userId);
        assertThat(storedHash).isEqualTo(AuthTokenService.hash(rawToken)).isNotEqualTo(rawToken);

        // Sign-in before verification is always 401 AUTH_FAILED, even with the right password.
        ResponseEntity<JsonNode> wrongPass = login(email, "Wrong-Pass-1!");
        assertThat(wrongPass.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(wrongPass.getBody().at("/error/code").asText()).isEqualTo("AUTH_FAILED");

        ResponseEntity<JsonNode> unverifiedByEmail = login(email, "Strong-Pass-1!");
        assertThat(unverifiedByEmail.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(unverifiedByEmail.getBody().at("/error/code").asText()).isEqualTo("AUTH_FAILED");

        ResponseEntity<JsonNode> unverifiedByUsername = login(username, "Strong-Pass-1!");
        assertThat(unverifiedByUsername.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(unverifiedByUsername.getBody().at("/error/code").asText()).isEqualTo("AUTH_FAILED");

        // Verify e-mail with password: activates user, creates COMPANY workspace (OWNER) + "Genel" project, signs in.
        ResponseEntity<JsonNode> verified = postVerify(rawToken, "Strong-Pass-1!");
        assertThat(verified.getStatusCode()).isEqualTo(HttpStatus.OK);
        String accessToken = verified.getBody().at("/data/token").asText();
        assertThat(accessToken).isNotBlank();
        assertThat(verified.getBody().at("/data/must_change_password").asBoolean()).isFalse();
        assertThat(verified.getHeaders().get(HttpHeaders.SET_COOKIE))
                .anySatisfy(cookie -> assertThat(cookie).contains("faultlens_refresh=").contains("HttpOnly"));

        Map<String, Object> activatedRow = owner.queryForMap(
                "SELECT activated_at, email_verified_at FROM users WHERE id = ?", userId);
        assertThat(activatedRow.get("activated_at")).isNotNull();
        assertThat(activatedRow.get("email_verified_at")).isNotNull();
        assertThat(owner.queryForObject("SELECT count(*) FROM pending_registrations WHERE user_id = ?",
                Long.class, userId)).isZero();

        // Caller immediately sees their COMPANY workspace (OWNER) and "Genel" project via the API.
        ResponseEntity<JsonNode> workspaces = get("/api/v1/workspaces", accessToken);
        assertThat(workspaces.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode wsList = workspaces.getBody().at("/data");
        assertThat(wsList).hasSize(1);
        JsonNode ws = wsList.get(0);
        createdWorkspaces.add(ws.at("/id").asLong());
        assertThat(ws.at("/name").asText()).isEqualTo("Acme " + suffix);
        assertThat(ws.at("/type").asText()).isEqualTo("COMPANY");
        assertThat(ws.at("/role").asText()).isEqualTo("OWNER");
        assertThat(ws.at("/projects")).hasSize(1);
        assertThat(ws.at("/projects/0/name").asText()).isEqualTo("Genel");
        assertThat(ws.at("/projects/0/slug").asText()).isEqualTo("genel");

        // Self-registered user is NOT a platform administrator.
        assertThat(get("/api/v1/platform/users", accessToken).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // Token cannot be reused a second time.
        ResponseEntity<JsonNode> secondUse = postVerify(rawToken, "Strong-Pass-1!");
        assertThat(secondUse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(secondUse.getBody().at("/error/code").asText()).isEqualTo("ALREADY_VERIFIED");
        assertThat(owner.queryForObject("SELECT count(*) FROM workspace_members WHERE user_id = ?",
                Long.class, userId)).isEqualTo(1L);

        // Normal password login now succeeds.
        ResponseEntity<JsonNode> signedIn = login(email, "Strong-Pass-1!");
        assertThat(signedIn.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void preHijackEndToEndWrongPasswordDoesNotConsumeTokenAndReRegistrationReplacesPendingAccount() {
        String suffix = shortId();
        String victimEmail = "victim." + suffix + "@example.test";
        String attackerUser = "atk-" + suffix;
        String victimUser = "vic-" + suffix;

        // 1. Attacker pre-registers victim's e-mail with attacker's password.
        ResponseEntity<JsonNode> attackerReg = postRegister(attackerUser, victimEmail, "Attacker-Pass-1!",
                "PERSONAL", "Evil Space", "tr", null);
        assertThat(attackerReg.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        long attackerAccountId = trackUserByUsername(attackerUser);

        ArgumentCaptor<String> attackerTokenCaptor = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendVerification(eq(victimEmail), eq(attackerUser), attackerTokenCaptor.capture(), eq("tr"));
        String attackerToken = attackerTokenCaptor.getValue();

        // 2. Victim receives attacker's link and cannot verify without knowing attacker's password.
        ResponseEntity<JsonNode> missingPass = exchange(HttpMethod.POST, "/api/v1/auth/verify-email", null,
                Map.of("token", attackerToken));
        assertThat(missingPass.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);

        ResponseEntity<JsonNode> wrongPass = postVerify(attackerToken, "Victim-Guess-1!");
        assertThat(wrongPass.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(wrongPass.getBody().at("/error/code").asText()).isEqualTo("VERIFICATION_FAILED");
        // Must not reveal attacker's username in the error response.
        assertThat(wrongPass.getBody().toString()).doesNotContain(attackerUser);
        // Token must NOT have been consumed by the failed password attempt.
        assertThat(owner.queryForObject("SELECT used_at FROM auth_tokens WHERE user_id = ?",
                Object.class, attackerAccountId)).isNull();

        // Wrong passwords are counted per TOKEN: attempts 2-4 still fail generically, the 5th burns the
        // link (INVALID_TOKEN) so even the attacker's own right password cannot use it any more.
        for (int i = 0; i < 3; i++) {
            ResponseEntity<JsonNode> again = postVerify(attackerToken, "Victim-Guess-" + (i + 2) + "!");
            assertThat(again.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(again.getBody().at("/error/code").asText()).isEqualTo("VERIFICATION_FAILED");
        }
        ResponseEntity<JsonNode> burned = postVerify(attackerToken, "Victim-Guess-9!");
        assertThat(burned.getBody().at("/error/code").asText()).isEqualTo("INVALID_TOKEN");
        assertThat(postVerify(attackerToken, "Attacker-Pass-1!").getBody().at("/error/code").asText())
                .isEqualTo("INVALID_TOKEN");

        // 3. Victim re-registers with their own e-mail, username, and password -> identical 202.
        clearInvocations(mailer);
        ResponseEntity<JsonNode> victimReg = postRegister(victimUser, victimEmail.toUpperCase(java.util.Locale.ROOT),
                "Victim-Pass-1!", "PERSONAL", "Victim Space", "tr", null);
        assertThat(victimReg.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(victimReg.getBody().at("/data")).isEqualTo(attackerReg.getBody().at("/data"));

        long victimAccountId = trackUserByUsername(victimUser);
        assertThat(victimAccountId).isNotEqualTo(attackerAccountId);
        // Attacker's pending account, tokens, and pending_registrations were deleted (cascaded).
        assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE id = ?", Long.class, attackerAccountId)).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM auth_tokens WHERE user_id = ?", Long.class, attackerAccountId)).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM pending_registrations WHERE user_id = ?", Long.class, attackerAccountId)).isZero();

        ArgumentCaptor<String> victimTokenCaptor = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendVerification(eq(victimEmail), eq(victimUser), victimTokenCaptor.capture(), eq("tr"));
        String victimToken = victimTokenCaptor.getValue();
        assertThat(victimToken).isNotEqualTo(attackerToken);

        // 4. Attacker's old token is invalid; attacker's password cannot verify victim's token or sign in.
        ResponseEntity<JsonNode> staleAttackerToken = postVerify(attackerToken, "Attacker-Pass-1!");
        assertThat(staleAttackerToken.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(staleAttackerToken.getBody().at("/error/code").asText()).isEqualTo("INVALID_TOKEN");

        ResponseEntity<JsonNode> attackerPassOnVictimToken = postVerify(victimToken, "Attacker-Pass-1!");
        assertThat(attackerPassOnVictimToken.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(attackerPassOnVictimToken.getBody().at("/error/code").asText()).isEqualTo("VERIFICATION_FAILED");

        ResponseEntity<JsonNode> attackerLogin = login(victimEmail, "Attacker-Pass-1!");
        assertThat(attackerLogin.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(attackerLogin.getBody().at("/error/code").asText()).isEqualTo("AUTH_FAILED");

        // 5. Victim verifies cleanly with their own token + password.
        ResponseEntity<JsonNode> victimVerified = postVerify(victimToken, "Victim-Pass-1!");
        assertThat(victimVerified.getStatusCode()).isEqualTo(HttpStatus.OK);
        String accessToken = victimVerified.getBody().at("/data/token").asText();
        JsonNode ws = get("/api/v1/workspaces", accessToken).getBody().at("/data/0");
        createdWorkspaces.add(ws.at("/id").asLong());
        assertThat(ws.at("/name").asText()).isEqualTo("Victim Space");
    }

    @Test
    void existingActivatedEmailReservesUsernameAndPreventsEnumerationAndEnforcesPolicies() {
        String suffix = shortId();
        String firstUsername = "orig-" + suffix;
        String email = "dup." + suffix + "@example.test";

        // Register and activate the legitimate account first.
        ResponseEntity<JsonNode> first = postRegister(firstUsername, email, "Strong-Pass-1!",
                "PERSONAL", "", "tr", null);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        trackUserByUsername(firstUsername);
        ArgumentCaptor<String> tokenCaptor = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendVerification(eq(email), eq(firstUsername), tokenCaptor.capture(), eq("tr"));
        ResponseEntity<JsonNode> verified = postVerify(tokenCaptor.getValue(), "Strong-Pass-1!");
        assertThat(verified.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode ws = get("/api/v1/workspaces", verified.getBody().at("/data/token").asText()).getBody().at("/data/0");
        createdWorkspaces.add(ws.at("/id").asLong());
        clearInvocations(mailer);

        // Same activated e-mail with a fresh username -> identical 202 body + already-registered mail.
        String probeUsername = "probe-" + suffix;
        ResponseEntity<JsonNode> duplicateEmail = postRegister(probeUsername, email.toUpperCase(java.util.Locale.ROOT),
                "Strong-Pass-2!", "PERSONAL", "My Space", "tr", null);
        assertThat(duplicateEmail.getStatusCode()).isEqualTo(first.getStatusCode());
        assertThat(duplicateEmail.getBody().at("/success")).isEqualTo(first.getBody().at("/success"));
        assertThat(duplicateEmail.getBody().at("/data")).isEqualTo(first.getBody().at("/data"));
        assertThat(duplicateEmail.getBody().at("/message")).isEqualTo(first.getBody().at("/message"));
        verify(mailer).sendAlreadyRegistered(eq(email), eq(firstUsername), eq("tr"));
        verify(mailer, never()).sendVerification(anyString(), anyString(), anyString(), anyString());

        // Anti-enumeration username reservation: probing probeUsername with another e-mail returns
        // 409 USERNAME_TAKEN for 48h, indistinguishable from a newly created pending account.
        ResponseEntity<JsonNode> reservedProbe = postRegister(probeUsername,
                "other." + suffix + "@example.test", "Strong-Pass-2!", "PERSONAL", "Other", "tr", null);
        assertThat(reservedProbe.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(reservedProbe.getBody().at("/error/code").asText()).isEqualTo("USERNAME_TAKEN");

        // Signing in with the reserved-but-nonexistent username returns 401 AUTH_FAILED (not 403).
        ResponseEntity<JsonNode> loginReserved = login(probeUsername, "Strong-Pass-2!");
        assertThat(loginReserved.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(loginReserved.getBody().at("/error/code").asText()).isEqualTo("AUTH_FAILED");

        // Taken username in DB -> 409 USERNAME_TAKEN.
        ResponseEntity<JsonNode> takenUsername = postRegister(firstUsername.toUpperCase(java.util.Locale.ROOT),
                "fresh." + suffix + "@example.test", "Strong-Pass-1!", "PERSONAL", "Space", "tr", null);
        assertThat(takenUsername.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(takenUsername.getBody().at("/error/code").asText()).isEqualTo("USERNAME_TAKEN");

        // Turkish password over 72 UTF-8 bytes -> 400 PASSWORD_TOO_LONG.
        ResponseEntity<JsonNode> turkishTooLong = postRegister("turk-" + suffix,
                "turk." + suffix + "@example.test", "ş".repeat(40), "PERSONAL", "Space", "tr", null);
        assertThat(turkishTooLong.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(turkishTooLong.getBody().at("/error/code").asText()).isEqualTo("PASSWORD_TOO_LONG");

        // Reserved username -> 400 RESERVED_USERNAME.
        ResponseEntity<JsonNode> reserved = postRegister("faultlens",
                "res." + suffix + "@example.test", "Strong-Pass-1!", "PERSONAL", "Space", "tr", null);
        assertThat(reserved.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(reserved.getBody().at("/error/code").asText()).isEqualTo("RESERVED_USERNAME");
    }

    @Test
    void expiredTokenIsRejectedAndResendIssuesFreshTokenCappedAtTheAccountsFortyEightHourEnd() {
        String suffix = shortId();
        String username = "exp-" + suffix;
        String email = "exp." + suffix + "@example.test";

        assertThat(postRegister(username, email, "Strong-Pass-1!", "PERSONAL", "Personal " + suffix, "tr", null)
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        long userId = trackUserByUsername(username);

        ArgumentCaptor<String> firstToken = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendVerification(eq(email), eq(username), firstToken.capture(), eq("tr"));

        // Force token expiry and backdate the account to 47 hours ago (one hour of its life left).
        owner.update("UPDATE auth_tokens SET expires_at = now() - interval '5 minutes' WHERE user_id = ?", userId);
        owner.update("UPDATE users SET created_at = now() - interval '47 hours' WHERE id = ?", userId);

        ResponseEntity<JsonNode> expiredResp = postVerify(firstToken.getValue(), "Strong-Pass-1!");
        assertThat(expiredResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(expiredResp.getBody().at("/error/code").asText()).isEqualTo("TOKEN_EXPIRED");
        assertThat(owner.queryForObject("SELECT activated_at FROM users WHERE id = ?", Object.class, userId)).isNull();

        clearInvocations(mailer);

        // Resend for existing unverified e-mail vs unknown e-mail return the same 202 body.
        ResponseEntity<JsonNode> resendReal = exchange(HttpMethod.POST, "/api/v1/auth/resend-verification", null,
                Map.of("email", email));
        ResponseEntity<JsonNode> resendUnknown = exchange(HttpMethod.POST, "/api/v1/auth/resend-verification", null,
                Map.of("email", "nobody." + suffix + "@example.test"));
        assertThat(resendReal.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(resendUnknown.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(resendReal.getBody().at("/data")).isEqualTo(resendUnknown.getBody().at("/data"));

        // A resend never extends the account: the fresh token ends no later than created_at + 48h
        // (about an hour from now), not issue + 24h.
        ArgumentCaptor<String> freshToken = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendVerification(eq(email), eq(username), freshToken.capture(), eq("tr"));
        Boolean cappedAtAccountEnd = owner.queryForObject(
                "SELECT t.expires_at <= u.created_at + interval '48 hours' + interval '1 second' "
                        + "AND t.expires_at > now() "
                        + "FROM auth_tokens t JOIN users u ON u.id = t.user_id "
                        + "WHERE t.token_hash = ?",
                Boolean.class, AuthTokenService.hash(freshToken.getValue()));
        assertThat(cappedAtAccountEnd).isTrue();

        // Fresh token verifies and creates a PERSONAL workspace.
        ResponseEntity<JsonNode> verified = postVerify(freshToken.getValue(), "Strong-Pass-1!");
        assertThat(verified.getStatusCode()).isEqualTo(HttpStatus.OK);
        String accessToken = verified.getBody().at("/data/token").asText();
        JsonNode ws = get("/api/v1/workspaces", accessToken).getBody().at("/data/0");
        createdWorkspaces.add(ws.at("/id").asLong());
        assertThat(ws.at("/type").asText()).isEqualTo("PERSONAL");
        assertThat(ws.at("/role").asText()).isEqualTo("OWNER");
    }

    @Test
    void pendingAccountPastFortyEightHoursDoesNotExistForSignInRegisterResendAndVerify() {
        String suffix = shortId();
        String username = "old-" + suffix;
        String email = "old." + suffix + "@example.test";
        assertThat(postRegister(username, email, "Strong-Pass-1!", "PERSONAL", "", "tr", null).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);
        long userId = trackUserByUsername(username);
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendVerification(eq(email), eq(username), token.capture(), eq("tr"));
        clearInvocations(mailer);

        // 49 hours old, the 24h token is already past too; keep it valid to prove the ACCOUNT expiry matters.
        owner.update("UPDATE users SET created_at = now() - interval '49 hours' WHERE id = ?", userId);
        owner.update("UPDATE auth_tokens SET expires_at = now() + interval '1 hour' WHERE user_id = ?", userId);

        // Sign-in: identical to an unknown account.
        ResponseEntity<JsonNode> signIn = login(username, "Strong-Pass-1!");
        assertThat(signIn.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(signIn.getBody().at("/error/code").asText()).isEqualTo("AUTH_FAILED");

        // Verification: the account is gone (generic INVALID_TOKEN) and is removed.
        ResponseEntity<JsonNode> verifyResp = postVerify(token.getValue(), "Strong-Pass-1!");
        assertThat(verifyResp.getBody().at("/error/code").asText()).isEqualTo("INVALID_TOKEN");
        assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE id = ?", Long.class, userId)).isZero();

        // Register: the freed username and e-mail are usable at once (no 409), even without the cleanup job.
        String username2 = "old2-" + suffix;
        String email2 = "old2." + suffix + "@example.test";
        assertThat(postRegister(username2, email2, "Strong-Pass-1!", "PERSONAL", "", "tr", null).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);
        long userId2 = trackUserByUsername(username2);
        owner.update("UPDATE users SET created_at = now() - interval '49 hours' WHERE id = ?", userId2);
        assertThat(postRegister(username2, "other." + suffix + "@example.test", "Strong-Pass-1!",
                "PERSONAL", "", "tr", null).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        trackUserByUsername(username2);
        assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE id = ?", Long.class, userId2)).isZero();

        // Resend for an expired pending address sends nothing (same 202 as for an unknown address).
        String username3 = "old3-" + suffix;
        String email3 = "old3." + suffix + "@example.test";
        postRegister(username3, email3, "Strong-Pass-1!", "PERSONAL", "", "tr", null);
        long userId3 = trackUserByUsername(username3);
        owner.update("UPDATE users SET created_at = now() - interval '49 hours' WHERE id = ?", userId3);
        clearInvocations(mailer);
        ResponseEntity<JsonNode> resend = exchange(HttpMethod.POST, "/api/v1/auth/resend-verification", null,
                Map.of("email", email3));
        assertThat(resend.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        verify(mailer, never()).sendVerification(any(), any(), any(), any());
    }

    @Test
    void usernameReservationEndsExactlyWhenAPendingAccountWouldHaveExpired() {
        String suffix = shortId();
        String activeEmail = "act." + suffix + "@example.test";
        String active = "act-" + suffix;
        postRegister(active, activeEmail, "Strong-Pass-1!", "PERSONAL", "", "tr", null);
        trackUserByUsername(active);
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendVerification(eq(activeEmail), eq(active), token.capture(), eq("tr"));
        JsonNode ws = get("/api/v1/workspaces", postVerify(token.getValue(), "Strong-Pass-1!").getBody()
                .at("/data/token").asText()).getBody().at("/data/0");
        createdWorkspaces.add(ws.at("/id").asLong());

        // Attacker probes (name, activated e-mail): 202 and the name is reserved...
        String probe = "probe-" + suffix;
        assertThat(postRegister(probe, activeEmail, "Strong-Pass-1!", "PERSONAL", "", "tr", null).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);
        Long ttl = redis.getExpire(reservations.key(probe), TimeUnit.SECONDS);
        // ... until registration time + 48h, the very instant a pending account would expire.
        assertThat(ttl).isBetween(48L * 3600 - 60, 48L * 3600);
        // Somebody else cannot take it; the same e-mail may reuse its own reserved name.
        assertThat(postRegister(probe, "someone." + suffix + "@example.test", "Strong-Pass-1!", "PERSONAL", "",
                "tr", null).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(postRegister(probe, activeEmail, "Strong-Pass-1!", "PERSONAL", "", "tr", null).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);
    }

    @Test
    void registeringAgainWithYourOwnPendingUsernameAndEmailSucceedsAndLoginsAreIndistinguishable() {
        String suffix = shortId();
        String username = "again-" + suffix;
        String email = "again." + suffix + "@example.test";
        assertThat(postRegister(username, email, "Strong-Pass-1!", "PERSONAL", "", "tr", null).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);
        long first = trackUserByUsername(username);
        assertThat(postRegister(username, email, "Other-Pass-1!", "PERSONAL", "", "tr", null).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);
        long second = trackUserByUsername(username);
        assertThat(second).isNotEqualTo(first);
        assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE id = ?", Long.class, first)).isZero();

        // register(u, e, p) then login(u, p): identical answer whether e was new or already activated.
        String activatedEmail = "act2." + suffix + "@example.test";
        String activatedUser = "act2-" + suffix;
        postRegister(activatedUser, activatedEmail, "Strong-Pass-1!", "PERSONAL", "", "tr", null);
        trackUserByUsername(activatedUser);
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendVerification(eq(activatedEmail), eq(activatedUser), token.capture(), eq("tr"));
        JsonNode ws = get("/api/v1/workspaces", postVerify(token.getValue(), "Strong-Pass-1!").getBody()
                .at("/data/token").asText()).getBody().at("/data/0");
        createdWorkspaces.add(ws.at("/id").asLong());

        String newUser = "side-new-" + suffix;
        String probeUser = "side-old-" + suffix;
        postRegister(newUser, "fresh." + suffix + "@example.test", "Probe-Pass-1!", "PERSONAL", "", "tr", null);
        trackUserByUsername(newUser);
        postRegister(probeUser, activatedEmail, "Probe-Pass-1!", "PERSONAL", "", "tr", null);
        ResponseEntity<JsonNode> loginNew = login(newUser, "Probe-Pass-1!");
        ResponseEntity<JsonNode> loginExisting = login(probeUser, "Probe-Pass-1!");
        assertThat(loginNew.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(loginExisting.getStatusCode()).isEqualTo(loginNew.getStatusCode());
        assertThat(loginExisting.getBody().at("/error/code")).isEqualTo(loginNew.getBody().at("/error/code"));
        assertThat(loginExisting.getBody().at("/error/message")).isEqualTo(loginNew.getBody().at("/error/message"));
    }

    @Test
    void verifyHasItsOwnPerTokenLimiterAndIsNotLockedThroughTheLoginEndpoint() {
        String suffix = shortId();
        String username = "lim-" + suffix;
        String email = "lim." + suffix + "@example.test";
        postRegister(username, email, "Strong-Pass-1!", "PERSONAL", "", "tr", null);
        trackUserByUsername(username);
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendVerification(eq(email), eq(username), token.capture(), eq("tr"));

        // An attacker trips the sign-in lockout of this identifier through /login.
        for (int i = 0; i < 6; i++) {
            login(email, "guess-" + i);
        }
        assertThat(login(email, "Strong-Pass-1!").getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

        // The real owner can still verify with the token and password.
        ResponseEntity<JsonNode> verified = postVerify(token.getValue(), "Strong-Pass-1!");
        assertThat(verified.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode ws = get("/api/v1/workspaces", verified.getBody().at("/data/token").asText())
                .getBody().at("/data/0");
        createdWorkspaces.add(ws.at("/id").asLong());
    }

    @Test
    void dailyMailCapPerAddressApplyesBesideTheHourlyCap() {
        String suffix = shortId();
        String email = "daily." + suffix + "@example.test";
        long originalHourly = authProperties.getMailRateLimitPerHourPerEmail();
        long originalDaily = authProperties.getMailRateLimitPerDayPerEmail();
        authProperties.setMailRateLimitPerHourPerEmail(100);
        authProperties.setMailRateLimitPerDayPerEmail(2);
        try {
            for (int i = 0; i < 2; i++) {
                assertThat(exchange(HttpMethod.POST, "/api/v1/auth/resend-verification", null,
                        Map.of("email", email)).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
            }
            ResponseEntity<JsonNode> limited = exchange(HttpMethod.POST, "/api/v1/auth/resend-verification", null,
                    Map.of("email", email));
            assertThat(limited.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            assertRetryAfterPositive(limited);
        } finally {
            authProperties.setMailRateLimitPerHourPerEmail(originalHourly);
            authProperties.setMailRateLimitPerDayPerEmail(originalDaily);
        }
    }

    @Test
    void concurrentRegistrationsForOneUsernameBehaveTheSameWhetherTheEmailIsActivatedOrNew() throws Exception {
        String suffix = shortId();
        String activatedEmail = "conc-act." + suffix + "@example.test";
        activateAccount("conc-act-" + suffix, activatedEmail, "Strong-Pass-1!");
        long originalIp = authProperties.getRegisterRateLimitPerHourPerIp();
        long originalHourly = authProperties.getMailRateLimitPerHourPerEmail();
        authProperties.setRegisterRateLimitPerHourPerIp(1000);
        authProperties.setMailRateLimitPerHourPerEmail(1000);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 6; round++) {
                boolean activatedPath = round % 2 == 0;
                String name = "race" + round + "-" + suffix;
                String firstEmail = activatedPath ? activatedEmail : "race-new" + round + "." + suffix + "@example.test";
                String secondEmail = "race-other" + round + "." + suffix + "@example.test";
                CountDownLatch start = new CountDownLatch(1);
                Future<ResponseEntity<JsonNode>> a = pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return postRegister(name, firstEmail, "Strong-Pass-1!", "PERSONAL", "", "tr", null);
                });
                Future<ResponseEntity<JsonNode>> b = pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return postRegister(name, secondEmail, "Strong-Pass-1!", "PERSONAL", "", "tr", null);
                });
                start.countDown();
                List<HttpStatus> statuses = List.of(
                        HttpStatus.valueOf(a.get(20, TimeUnit.SECONDS).getStatusCode().value()),
                        HttpStatus.valueOf(b.get(20, TimeUnit.SECONDS).getStatusCode().value()));
                // Same shape on every path: exactly one winner (202) and one USERNAME_TAKEN (409).
                assertThat(statuses).as("round %d activatedPath=%s", round, activatedPath)
                        .containsExactlyInAnyOrder(HttpStatus.ACCEPTED, HttpStatus.CONFLICT);
                owner.query("SELECT id FROM users WHERE lower(username) = lower(?)",
                        (rs, row) -> createdUsers.add(rs.getLong(1)), name);
            }
        } finally {
            pool.shutdownNow();
            authProperties.setRegisterRateLimitPerHourPerIp(originalIp);
            authProperties.setMailRateLimitPerHourPerEmail(originalHourly);
        }
    }

    @Test
    void lockoutCountersCannotTellANewEmailFromAnActivatedOne() {
        String suffix = shortId();
        String newEmail = "lock-new." + suffix + "@example.test";
        String newUser = "lock-new-" + suffix;
        String activatedEmail = "lock-act." + suffix + "@example.test";
        String probeUser = "lock-probe-" + suffix;
        activateAccount("lock-act-" + suffix, activatedEmail, "Strong-Pass-1!");
        postRegister(newUser, newEmail, "Probe-Pass-1!", "PERSONAL", "", "tr", null);
        trackUserByUsername(newUser);
        postRegister(probeUser, activatedEmail, "Probe-Pass-1!", "PERSONAL", "", "tr", null);

        // Lock the username five times, then try the e-mail: a username-and-e-mail shared counter
        // (pending accounts keyed by id) would answer 429 only on the new-e-mail side.
        for (int i = 0; i < 5; i++) {
            login(newUser, "guess-" + i);
            login(probeUser, "guess-" + i);
        }
        ResponseEntity<JsonNode> viaNewEmail = login(newEmail, "Probe-Pass-1!");
        ResponseEntity<JsonNode> viaActivatedEmail = login(activatedEmail, "Probe-Pass-1!");
        assertThat(viaNewEmail.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(viaActivatedEmail.getStatusCode()).isEqualTo(viaNewEmail.getStatusCode());
        // The username itself is locked identically on both sides.
        assertThat(login(newUser, "Probe-Pass-1!").getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(login(probeUser, "Probe-Pass-1!").getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void parallelWrongPasswordBurstOnOneTokenIsCappedBeforeAnyBcryptWork() throws Exception {
        String suffix = shortId();
        String username = "burst-" + suffix;
        String email = "burst." + suffix + "@example.test";
        postRegister(username, email, "Strong-Pass-1!", "PERSONAL", "", "tr", null);
        long userId = trackUserByUsername(username);
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendVerification(eq(email), eq(username), token.capture(), eq("tr"));
        long originalLimit = authProperties.getVerifyRateLimitPerHourPerIp();
        authProperties.setVerifyRateLimitPerHourPerIp(1000);
        ExecutorService pool = Executors.newFixedThreadPool(12);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            for (int i = 0; i < 24; i++) {
                int n = i;
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return postVerify(token.getValue(), "Wrong-Guess-" + n + "!");
                }));
            }
            start.countDown();
            long failed = 0;
            for (Future<ResponseEntity<JsonNode>> future : futures) {
                String code = future.get(30, TimeUnit.SECONDS).getBody().at("/error/code").asText();
                if ("VERIFICATION_FAILED".equals(code)) {
                    failed++;
                }
            }
            // Only the first N-1 reservations answer "wrong password"; the Nth burns the token and the
            // rest are refused without checking a password at all.
            assertThat(failed).isLessThanOrEqualTo(authProperties.getVerifyMaxAttemptsPerToken() - 1);
            assertThat(owner.queryForObject("SELECT failed_attempts FROM auth_tokens WHERE user_id = ?",
                    Integer.class, userId)).isEqualTo(authProperties.getVerifyMaxAttemptsPerToken());
            assertThat(postVerify(token.getValue(), "Strong-Pass-1!").getBody().at("/error/code").asText())
                    .isEqualTo("INVALID_TOKEN");
        } finally {
            pool.shutdownNow();
            authProperties.setVerifyRateLimitPerHourPerIp(originalLimit);
        }
    }

    @Test
    void correctPasswordStillWorksOnTheLastAllowedAttemptAndVerifyIsRateLimitedPerIp() {
        String suffix = shortId();
        String username = "last-" + suffix;
        String email = "last." + suffix + "@example.test";
        postRegister(username, email, "Strong-Pass-1!", "PERSONAL", "", "tr", null);
        trackUserByUsername(username);
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendVerification(eq(email), eq(username), token.capture(), eq("tr"));

        int max = authProperties.getVerifyMaxAttemptsPerToken();
        for (int i = 0; i < max - 1; i++) {
            assertThat(postVerify(token.getValue(), "Wrong-Guess-" + i + "!").getBody().at("/error/code").asText())
                    .isEqualTo("VERIFICATION_FAILED");
        }
        ResponseEntity<JsonNode> verified = postVerify(token.getValue(), "Strong-Pass-1!");
        assertThat(verified.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode ws = get("/api/v1/workspaces", verified.getBody().at("/data/token").asText())
                .getBody().at("/data/0");
        createdWorkspaces.add(ws.at("/id").asLong());

        long originalLimit = authProperties.getVerifyRateLimitPerHourPerIp();
        authProperties.setVerifyRateLimitPerHourPerIp(2);
        try {
            clearRedisAuthState();
            postVerify("whatever-token-1", "Wrong-Guess-1!");
            postVerify("whatever-token-2", "Wrong-Guess-1!");
            ResponseEntity<JsonNode> limited = postVerify("whatever-token-3", "Wrong-Guess-1!");
            assertThat(limited.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            assertRetryAfterPositive(limited);
        } finally {
            authProperties.setVerifyRateLimitPerHourPerIp(originalLimit);
        }
    }

    /** Registers and verifies an account (tracking its user and workspace for clean-up). */
    private void activateAccount(String username, String email, String password) {
        assertThat(postRegister(username, email, password, "PERSONAL", "", "tr", null).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);
        trackUserByUsername(username);
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendVerification(eq(email), eq(username), token.capture(), eq("tr"));
        ResponseEntity<JsonNode> verified = postVerify(token.getValue(), password);
        assertThat(verified.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode ws = get("/api/v1/workspaces", verified.getBody().at("/data/token").asText())
                .getBody().at("/data/0");
        createdWorkspaces.add(ws.at("/id").asLong());
        clearInvocations(mailer);
    }

    @Test
    void registrationDisabledReturns403ForRegisterResendAndVerifyEmail() {
        String suffix = shortId();
        String username = "dis-" + suffix;
        String email = "dis." + suffix + "@example.test";

        // Create a valid pending token while enabled, then disable registration.
        assertThat(postRegister(username, email, "Strong-Pass-1!", "PERSONAL", "Space", "tr", null)
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        trackUserByUsername(username);
        ArgumentCaptor<String> tokenCaptor = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendVerification(eq(email), eq(username), tokenCaptor.capture(), eq("tr"));

        authProperties.setRegistrationEnabled(false);

        ResponseEntity<JsonNode> config = get("/api/v1/auth/config", null);
        assertThat(config.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(config.getBody().at("/data/registration_enabled").asBoolean()).isFalse();

        ResponseEntity<JsonNode> reg = postRegister("disabled-" + shortId(),
                "disabled." + shortId() + "@example.test", "Strong-Pass-1!", "PERSONAL", "Space", "tr", null);
        assertThat(reg.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(reg.getBody().at("/error/code").asText()).isEqualTo("REGISTRATION_DISABLED");

        ResponseEntity<JsonNode> resend = exchange(HttpMethod.POST, "/api/v1/auth/resend-verification", null,
                Map.of("email", email));
        assertThat(resend.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resend.getBody().at("/error/code").asText()).isEqualTo("REGISTRATION_DISABLED");

        ResponseEntity<JsonNode> verifyBlocked = postVerify(tokenCaptor.getValue(), "Strong-Pass-1!");
        assertThat(verifyBlocked.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(verifyBlocked.getBody().at("/error/code").asText()).isEqualTo("REGISTRATION_DISABLED");
    }

    @Test
    void rateLimitsPerEmailPerIpv4AndPerIpv6Prefix64AndIgnoresUntrustedXForwardedFor() {
        String suffix = shortId();
        String email = "limit." + suffix + "@example.test";

        // 3 mails/hour per e-mail: 1st via register + 2 via resend succeed; 4th -> 429 + Retry-After.
        assertThat(postRegister("lim-" + suffix, email, "Strong-Pass-1!", "PERSONAL", "Space", "tr", null)
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        trackUserByUsername("lim-" + suffix);

        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/resend-verification", null, Map.of("email", email))
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/resend-verification", null, Map.of("email", email))
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        ResponseEntity<JsonNode> fourthMail = exchange(HttpMethod.POST, "/api/v1/auth/resend-verification", null,
                Map.of("email", email));
        assertThat(fourthMail.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(fourthMail.getBody().at("/error/code").asText()).isEqualTo("RATE_LIMITED");
        assertRetryAfterPositive(fourthMail);

        // Reset Redis counters and test per-IP limit (10/hour) while forging X-Forwarded-For from untrusted peer.
        clearRedisAuthState();
        authProperties.setTrustedProxies(List.of());

        for (int i = 0; i < 10; i++) {
            String u = "ip-" + suffix + "-" + i;
            ResponseEntity<JsonNode> ok = postRegister(u, u + "@example.test", "Strong-Pass-1!",
                    "PERSONAL", "Space " + i, "tr", "203.0.113." + (i + 1));
            assertThat(ok.getStatusCode()).as("attempt %d", i + 1).isEqualTo(HttpStatus.ACCEPTED);
            trackUserByUsername(u);
        }

        // 11th request uses yet another spoofed X-Forwarded-For, but untrusted peer still hits 127.0.0.1's limit.
        ResponseEntity<JsonNode> eleventh = postRegister("ip-" + suffix + "-10",
                "ip-" + suffix + "-10@example.test", "Strong-Pass-1!", "PERSONAL", "Space 10", "tr", "203.0.113.99");
        assertThat(eleventh.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(eleventh.getBody().at("/error/code").asText()).isEqualTo("RATE_LIMITED");
        assertRetryAfterPositive(eleventh);

        // Once localhost is configured as a trusted proxy, a distinct IPv4 succeeds.
        authProperties.setTrustedProxies(List.of("127.0.0.1/32", "::1/128"));
        String trustedUser = "trusted-" + suffix;
        ResponseEntity<JsonNode> fromTrustedProxy = postRegister(trustedUser,
                trustedUser + "@example.test", "Strong-Pass-1!", "PERSONAL", "Trusted Space", "tr", "198.51.100.77");
        assertThat(fromTrustedProxy.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        trackUserByUsername(trustedUser);

        // IPv6 /64 prefix bucketing: 10 requests with distinct host suffixes in the same /64 exhaust the bucket.
        for (int i = 0; i < 10; i++) {
            String u = "v6-" + suffix + "-" + i;
            ResponseEntity<JsonNode> ok = postRegister(u, u + "@example.test", "Strong-Pass-1!",
                    "PERSONAL", "V6 " + i, "tr", "2001:db8:cafe:1111::" + Integer.toHexString(i + 1));
            assertThat(ok.getStatusCode()).as("IPv6 attempt %d", i + 1).isEqualTo(HttpStatus.ACCEPTED);
            trackUserByUsername(u);
        }
        ResponseEntity<JsonNode> eleventhV6Same64 = postRegister("v6-" + suffix + "-10",
                "v6-" + suffix + "-10@example.test", "Strong-Pass-1!", "PERSONAL", "V6 10", "tr",
                "2001:db8:cafe:1111:ffff::99");
        assertThat(eleventhV6Same64.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(eleventhV6Same64.getBody().at("/error/code").asText()).isEqualTo("RATE_LIMITED");
        assertRetryAfterPositive(eleventhV6Same64);

        // A different IPv6 /64 subnet gets its own bucket.
        String otherV6User = "v6other-" + suffix;
        ResponseEntity<JsonNode> otherV6Subnet = postRegister(otherV6User, otherV6User + "@example.test",
                "Strong-Pass-1!", "PERSONAL", "V6 Other", "tr", "2001:db8:cafe:2222::1");
        assertThat(otherV6Subnet.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        trackUserByUsername(otherV6User);
    }

    @Test
    void cleanupJobRemovesUnverifiedAccountsOlderThan48HoursAndFreesUsernameAndEmail() {
        String suffix = shortId();
        String staleUser = "stale-" + suffix;
        String staleEmail = "stale." + suffix + "@example.test";
        String freshUser = "fresh-" + suffix;
        String freshEmail = "fresh." + suffix + "@example.test";

        assertThat(postRegister(staleUser, staleEmail, "Strong-Pass-1!", "PERSONAL", "Stale", "tr", null)
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        long staleId = trackUserByUsername(staleUser);

        assertThat(postRegister(freshUser, freshEmail, "Strong-Pass-1!", "PERSONAL", "Fresh", "tr", null)
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        long freshId = trackUserByUsername(freshUser);

        // Backdate the stale account to 49 hours ago; keep fresh at 1 hour ago.
        owner.update("UPDATE users SET created_at = now() - interval '49 hours' WHERE id = ?", staleId);
        owner.update("UPDATE users SET created_at = now() - interval '1 hour' WHERE id = ?", freshId);

        int removed = cleanupJob.cleanupExpired();
        assertThat(removed).isGreaterThanOrEqualTo(1);

        assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE id = ?", Long.class, staleId)).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM auth_tokens WHERE user_id = ?", Long.class, staleId)).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM pending_registrations WHERE user_id = ?", Long.class, staleId)).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM users WHERE id = ?", Long.class, freshId)).isEqualTo(1L);

        // Both username and e-mail are now free to register again.
        clearRedisAuthState();
        ResponseEntity<JsonNode> reRegistered = postRegister(staleUser, staleEmail, "Strong-Pass-2!",
                "PERSONAL", "Reborn", "tr", null);
        assertThat(reRegistered.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        trackUserByUsername(staleUser);
    }

    @Test
    void verifyEmailRollsBackAtomicallyIfWorkspaceProvisioningFails() {
        String suffix = shortId();
        String username = "atom-" + suffix;
        String email = "atom." + suffix + "@example.test";

        assertThat(postRegister(username, email, "Strong-Pass-1!", "COMPANY", "Atomic Corp " + suffix, "tr", null)
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        long userId = trackUserByUsername(username);

        ArgumentCaptor<String> tokenCaptor = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendVerification(eq(email), eq(username), tokenCaptor.capture(), eq("tr"));
        String rawToken = tokenCaptor.getValue();

        doThrow(new RuntimeException("simulated provisioning failure"))
                .when(workspaceProvisioner)
                .provisionForNewAccount(anyLong(), anyString(), any(), anyString());

        ResponseEntity<JsonNode> failed = postVerify(rawToken, "Strong-Pass-1!");
        assertThat(failed.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);

        // Entire transaction rolled back: token still unused, user still unverified, pending registration intact.
        assertThat(owner.queryForObject("SELECT used_at FROM auth_tokens WHERE user_id = ?", Object.class, userId)).isNull();
        assertThat(owner.queryForObject("SELECT activated_at FROM users WHERE id = ?", Object.class, userId)).isNull();
        assertThat(owner.queryForObject("SELECT email_verified_at FROM users WHERE id = ?", Object.class, userId)).isNull();
        assertThat(owner.queryForObject("SELECT count(*) FROM pending_registrations WHERE user_id = ?",
                Long.class, userId)).isEqualTo(1L);
        assertThat(owner.queryForObject("SELECT count(*) FROM workspace_members WHERE user_id = ?",
                Long.class, userId)).isZero();

        // Removing the simulated failure lets the exact same token succeed cleanly.
        reset(workspaceProvisioner);
        ResponseEntity<JsonNode> retried = postVerify(rawToken, "Strong-Pass-1!");
        assertThat(retried.getStatusCode()).isEqualTo(HttpStatus.OK);
        String accessToken = retried.getBody().at("/data/token").asText();
        JsonNode ws = get("/api/v1/workspaces", accessToken).getBody().at("/data/0");
        createdWorkspaces.add(ws.at("/id").asLong());
        assertThat(ws.at("/role").asText()).isEqualTo("OWNER");
        assertThat(ws.at("/projects/0/name").asText()).isEqualTo("Genel");
    }

    @Test
    void parallelResendsLeaveOneValidTokenAndParallelVerifiesProvisionExactlyOnce() throws Exception {
        String suffix = shortId();
        String username = "conc-" + suffix;
        String email = "conc." + suffix + "@example.test";

        assertThat(postRegister(username, email, "Strong-Pass-1!", "COMPANY", "Conc " + suffix, "tr", null)
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        long userId = trackUserByUsername(username);
        clearRedisAuthState();

        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            // 3 parallel resends: row lock in AuthTokenService.issue ensures strictly 1 unused token remains.
            CountDownLatch resendStart = new CountDownLatch(1);
            List<Future<ResponseEntity<JsonNode>>> resendFutures = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                resendFutures.add(pool.submit(() -> {
                    resendStart.await(5, TimeUnit.SECONDS);
                    return exchange(HttpMethod.POST, "/api/v1/auth/resend-verification", null, Map.of("email", email));
                }));
            }
            resendStart.countDown();
            for (Future<ResponseEntity<JsonNode>> future : resendFutures) {
                assertThat(future.get(15, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
            }

            Long activeTokens = owner.queryForObject(
                    "SELECT count(*) FROM auth_tokens WHERE user_id = ? AND type = 'EMAIL_VERIFY' AND used_at IS NULL",
                    Long.class, userId);
            assertThat(activeTokens).isEqualTo(1L);

            // Capture the latest issued token (whichever resend finished last).
            ArgumentCaptor<String> tokens = ArgumentCaptor.forClass(String.class);
            verify(mailer, org.mockito.Mockito.atLeast(4))
                    .sendVerification(eq(email), eq(username), tokens.capture(), eq("tr"));
            String activeHash = owner.queryForObject(
                    "SELECT token_hash FROM auth_tokens WHERE user_id = ? AND type = 'EMAIL_VERIFY' AND used_at IS NULL",
                    String.class, userId);
            String winningToken = tokens.getAllValues().stream()
                    .filter(t -> AuthTokenService.hash(t).equals(activeHash))
                    .findFirst()
                    .orElseThrow();

            // 3 parallel verify-email submissions with the same valid token+password:
            // strictly 1 succeeds (200 OK) and strictly 1 workspace is provisioned.
            CountDownLatch verifyStart = new CountDownLatch(1);
            List<Future<ResponseEntity<JsonNode>>> verifyFutures = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                verifyFutures.add(pool.submit(() -> {
                    verifyStart.await(5, TimeUnit.SECONDS);
                    return postVerify(winningToken, "Strong-Pass-1!");
                }));
            }
            verifyStart.countDown();

            int okCount = 0;
            int badRequestCount = 0;
            String winnerJwt = null;
            for (Future<ResponseEntity<JsonNode>> future : verifyFutures) {
                ResponseEntity<JsonNode> resp = future.get(15, TimeUnit.SECONDS);
                if (resp.getStatusCode() == HttpStatus.OK) {
                    okCount++;
                    winnerJwt = resp.getBody().at("/data/token").asText();
                } else {
                    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    badRequestCount++;
                }
            }
            assertThat(okCount).isEqualTo(1);
            assertThat(badRequestCount).isEqualTo(2);
            assertThat(owner.queryForObject("SELECT count(*) FROM workspace_members WHERE user_id = ?",
                    Long.class, userId)).isEqualTo(1L);

            JsonNode ws = get("/api/v1/workspaces", winnerJwt).getBody().at("/data/0");
            createdWorkspaces.add(ws.at("/id").asLong());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void mailFailureLogsMaskedRecipientOnlyAndNeverLeaksAddressOrToken() {
        String suffix = shortId();
        String username = "mfail-" + suffix;
        String email = "mailfail." + suffix + "@example.test";

        doThrow(new RuntimeException("SMTP 550 rejected recipient " + email + " for token=raw-secret-tok-999"))
                .when(mailer)
                .sendVerification(eq(email), eq(username), anyString(), eq("tr"));

        Logger logger = (Logger) LoggerFactory.getLogger(RegistrationService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            ResponseEntity<JsonNode> response = postRegister(username, email, "Strong-Pass-1!",
                    "PERSONAL", "Space", "tr", null);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
            trackUserByUsername(username);

            String combined = appender.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .reduce("", (a, b) -> a + "\n" + b);
            assertThat(combined).contains("m***@e***.test");
            assertThat(combined).doesNotContain(email);
            assertThat(combined).doesNotContain("raw-secret-tok-999");
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void unconfiguredSmtpDisablesRegistrationAndPasswordResetEvenWhenFlagIsTrue() {
        authProperties.setRegistrationEnabled(true);
        authProperties.setPasswordResetEnabled(true);
        // Reset spy so real SmtpAccountMailer.isConfigured() runs (spring.mail.host is empty in base IT).
        reset(mailer);

        ResponseEntity<JsonNode> config = get("/api/v1/auth/config", null);
        assertThat(config.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(config.getBody().at("/data/registration_enabled").asBoolean()).isFalse();
        assertThat(config.getBody().at("/data/password_reset_enabled").asBoolean()).isFalse();

        ResponseEntity<JsonNode> reg = postRegister(
                "nosmtp-" + shortId(), "nosmtp@example.test", "Strong-Pass-1!",
                "PERSONAL", "Space", "tr", null);
        assertThat(reg.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(reg.getBody().at("/error/code").asText()).isEqualTo("REGISTRATION_DISABLED");

        ResponseEntity<JsonNode> resend = exchange(HttpMethod.POST, "/api/v1/auth/resend-verification", null,
                Map.of("email", "nosmtp@example.test"));
        assertThat(resend.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resend.getBody().at("/error/code").asText()).isEqualTo("REGISTRATION_DISABLED");

        ResponseEntity<JsonNode> verify = postVerify("some-token", "Strong-Pass-1!");
        assertThat(verify.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(verify.getBody().at("/error/code").asText()).isEqualTo("REGISTRATION_DISABLED");

        ResponseEntity<JsonNode> forgot = exchange(HttpMethod.POST, "/api/v1/auth/forgot-password", null,
                Map.of("email", "nosmtp@example.test"));
        assertThat(forgot.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(forgot.getBody().at("/error/code").asText()).isEqualTo("PASSWORD_RESET_DISABLED");

        ResponseEntity<JsonNode> resetResp = exchange(HttpMethod.POST, "/api/v1/auth/reset-password", null,
                Map.of("token", "some-token", "new_password", "Strong-Pass-2!"));
        assertThat(resetResp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resetResp.getBody().at("/error/code").asText()).isEqualTo("PASSWORD_RESET_DISABLED");
    }

    private ResponseEntity<JsonNode> postRegister(
            String username, String email, String password, String accountType,
            String workspaceName, String locale, String xForwardedFor) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (xForwardedFor != null) {
            headers.set("X-Forwarded-For", xForwardedFor);
        }
        Map<String, Object> body = new java.util.HashMap<>(Map.of(
                "username", username,
                "email", email,
                "password", password,
                "account_type", accountType,
                "workspace_name", workspaceName));
        if (locale != null) {
            body.put("locale", locale);
        }
        return rest.exchange("/api/v1/auth/register", HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> postVerify(String token, String password) {
        return exchange(HttpMethod.POST, "/api/v1/auth/verify-email", null,
                Map.of("token", token, "password", password));
    }

    private long trackUserByUsername(String username) {
        long id = owner.queryForObject("SELECT id FROM users WHERE lower(username) = lower(?)", Long.class, username);
        createdUsers.add(id);
        return id;
    }

    private void clearRedisAuthState() {
        for (String pattern : List.of(
                "faultlens:auth-rate:*",
                "faultlens:auth:reserved-username:*",
                "faultlens:login-failures:*")) {
            Set<String> keys = redis.keys(pattern);
            if (keys != null && !keys.isEmpty()) {
                redis.delete(keys);
            }
        }
    }

    private static void assertRetryAfterPositive(ResponseEntity<JsonNode> response) {
        String retryAfter = response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER);
        assertThat(retryAfter).isNotBlank();
        assertThat(Long.parseLong(retryAfter)).isPositive();
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
