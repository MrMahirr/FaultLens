package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import com.faultlens.api.account.AuthProperties;
import com.faultlens.api.account.AuthTokenService;
import com.faultlens.api.exception.ServiceUnavailableException;
import com.faultlens.api.security.RefreshTokenStore;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * End-to-end SMTP + Mailpit integration tests for password reset, activated-account e-mail
 * confirmation, e-mail change security, token invalidation, fail-closed revocation, and
 * registration verification e-mails (P11 / 14).
 *
 * <p>Uses a real {@code axllent/mailpit:v1.35.1} container and reads delivered messages through
 * Mailpit's HTTP API. Asynchronous SMTP resilience against a hanging server is tested in the
 * dedicated {@link AsyncMailDeliveryIT} context so this shared Mailpit bean is never mutated.
 */
class PasswordResetIT extends AbstractIntegrationTest {
    private static final Pattern RESET_LINK = Pattern.compile("http://localhost:3000/reset-password#token=([A-Za-z0-9_-]+)");
    private static final Pattern VERIFY_LINK = Pattern.compile("http://localhost:3000/verify-email#token=([A-Za-z0-9_-]+)");
    private static final Pattern CONFIRM_LINK = Pattern.compile("http://localhost:3000/confirm-email#token=([A-Za-z0-9_-]+)");
    private static final Pattern EMAIL_CHANGE_LINK = Pattern.compile("http://localhost:3000/confirm-email-change#token=([A-Za-z0-9_-]+)");
    private static final ObjectMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:v1.35.1")
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/api/v1/messages").forPort(8025).forStatusCode(200));

    static {
        MAILPIT.start();
    }

    @DynamicPropertySource
    static void mailpitProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.mail.host", MAILPIT::getHost);
        registry.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
        registry.add("spring.mail.properties.mail.smtp.auth", () -> "false");
        registry.add("spring.mail.properties.mail.smtp.starttls.enable", () -> "false");
        registry.add("faultlens.notifications.app-url", () -> "http://localhost:3000");
        registry.add("faultlens.notifications.mail-from", () -> "FaultLens <noreply@faultlens.test>");
    }

    @Autowired
    private AuthProperties authProperties;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private StringRedisTemplate redis;

    @MockitoSpyBean
    private RefreshTokenStore refreshTokenStore;

    private final JdbcTemplate owner = ownerJdbc();
    private final List<Long> createdUsers = new ArrayList<>();
    private final List<Long> createdWorkspaces = new ArrayList<>();

    /** The seeded admin's {@code email_verified_at} before a test touched it (restored in cleanUp). */
    private Timestamp adminVerifiedAtBefore;
    private boolean adminVerifiedAtCaptured;

    private boolean originalRegistrationEnabled;
    private boolean originalPasswordResetEnabled;
    private List<String> originalTrustedProxies;

    @BeforeEach
    void setUp() throws Exception {
        originalRegistrationEnabled = authProperties.isRegistrationEnabled();
        originalPasswordResetEnabled = authProperties.isPasswordResetEnabled();
        originalTrustedProxies = List.copyOf(authProperties.getTrustedProxies());
        authProperties.setRegistrationEnabled(true);
        authProperties.setPasswordResetEnabled(true);
        authProperties.setTrustedProxies(List.of());
        reset(refreshTokenStore);
        clearRedisAuthState();
        clearMailpit();
    }

    @AfterEach
    void cleanUp() throws Exception {
        authProperties.setRegistrationEnabled(originalRegistrationEnabled);
        authProperties.setPasswordResetEnabled(originalPasswordResetEnabled);
        authProperties.setTrustedProxies(originalTrustedProxies);
        reset(refreshTokenStore);
        clearRedisAuthState();
        clearMailpit();
        if (adminVerifiedAtCaptured) {
            owner.update("UPDATE users SET email_verified_at = ? WHERE lower(username) = 'admin'", adminVerifiedAtBefore);
            adminVerifiedAtCaptured = false;
        }
        createdWorkspaces.forEach(id -> owner.update("DELETE FROM workspaces WHERE id = ?", id));
        createdWorkspaces.clear();
        createdUsers.forEach(id -> owner.update("DELETE FROM users WHERE id = ?", id));
        createdUsers.clear();
    }

    @Test
    void passwordResetEndToEndViaMailpitRevokesSessionsClearsLockoutAndSendsConfirmation() throws Exception {
        String suffix = shortId();
        String username = "rst-" + suffix;
        String email = "reset." + suffix + "@example.test";
        String oldPassword = "Old-Password-1!";
        String newPassword = "New-Password-2!";

        createActivatedUser(username, email, oldPassword, "en", null, true);

        // 1. Sign in to obtain a live refresh cookie, then lock the account via 5 failed attempts.
        ResponseEntity<JsonNode> initialLogin = login(email, oldPassword);
        assertThat(initialLogin.getStatusCode()).isEqualTo(HttpStatus.OK);
        String oldRefreshCookie = extractRefreshCookie(initialLogin);
        assertThat(oldRefreshCookie).isNotBlank();

        for (int i = 0; i < 5; i++) {
            assertThat(login(email, "Wrong-Pass-" + i).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        }
        ResponseEntity<JsonNode> locked = login(email, oldPassword);
        assertThat(locked.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(locked.getBody().at("/error/code").asText()).isEqualTo("LOGIN_LOCKED");

        // 2. Request password reset -> 202.
        ResponseEntity<JsonNode> forgot = postForgotPassword(email);
        assertThat(forgot.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(forgot.getBody().at("/data/status").asText()).isEqualTo("RESET_EMAIL_SENT");

        // 3. Read real e-mail from Mailpit HTTP API and extract fragment token.
        JsonNode resetMail = awaitMessageFor(email, "Reset your password");
        String html = resetMail.at("/HTML").asText();
        String text = resetMail.at("/Text").asText();
        assertThat(html).contains("Hi <strong>" + username + "</strong>");
        assertThat(text).contains("Hi " + username);

        String token = extractToken(RESET_LINK, html);
        assertThat(extractToken(RESET_LINK, text)).isEqualTo(token);

        // 4. Reset password -> 200, does NOT sign in, clears refresh cookie.
        ResponseEntity<JsonNode> resetResponse = postResetPassword(token, newPassword);
        assertThat(resetResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resetResponse.getBody().at("/data/status").asText()).isEqualTo("PASSWORD_RESET");
        assertThat(resetResponse.getBody().at("/data/token").isMissingNode()).isTrue();
        assertThat(resetResponse.getHeaders().get(HttpHeaders.SET_COOKIE))
                .anySatisfy(c -> assertThat(c).contains("faultlens_refresh=").contains("Max-Age=0"));

        // 5. Old refresh cookie is revoked -> 401.
        HttpHeaders refreshHeaders = new HttpHeaders();
        refreshHeaders.add(HttpHeaders.COOKIE, oldRefreshCookie);
        ResponseEntity<JsonNode> refreshResp = rest.exchange(
                "/api/v1/auth/refresh", HttpMethod.POST, new HttpEntity<>(refreshHeaders), JsonNode.class);
        assertThat(refreshResp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // 6. Lockout was cleared and new password signs in cleanly; old password is rejected.
        assertThat(login(email, oldPassword).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        ResponseEntity<JsonNode> newLogin = login(email, newPassword);
        assertThat(newLogin.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(newLogin.getBody().at("/data/token").asText()).isNotBlank();

        // 7. "Password changed" confirmation mail arrives asynchronously with accurate 15-min copy.
        JsonNode changedMail = awaitMessageFor(email, "Your password was changed");
        assertThat(changedMail.at("/HTML").asText())
                .contains("http://localhost:3000/login")
                .contains("within 15 minutes");
        assertThat(changedMail.at("/Text").asText())
                .contains("http://localhost:3000/login")
                .contains("within 15 minutes");
    }

    @Test
    void unverifiedSeededAdminAndUnverifiedOwnerCannotSelfResetUntilEmailConfirmed() throws Exception {
        String suffix = shortId();
        String unverifiedEmail = "unver." + suffix + "@example.test";
        String verifiedEmail = "ver." + suffix + "@example.test";
        String password = "Owner-Password-1!";

        // Ensure seeded admin has email_verified_at NULL (as V35 leaves existing users).
        String adminEmail = owner.queryForObject(
                "SELECT email FROM users WHERE lower(username) = 'admin'", String.class);
        adminVerifiedAtBefore = owner.queryForObject(
                "SELECT email_verified_at FROM users WHERE lower(username) = 'admin'", Timestamp.class);
        adminVerifiedAtCaptured = true;
        owner.update("UPDATE users SET email_verified_at = NULL WHERE lower(username) = 'admin'");
        assertThat(adminEmail).isNotBlank();

        long unverifiedId = createActivatedUser("unver-" + suffix, unverifiedEmail, password, "tr", null, false);
        createActivatedUser("ver-" + suffix, verifiedEmail, password, "tr", null, true);

        // 1. Seeded admin, unverified activated owner, and verified owner all get identical 202.
        ResponseEntity<JsonNode> rAdmin = postForgotPassword(adminEmail);
        ResponseEntity<JsonNode> rUnverified = postForgotPassword(unverifiedEmail);
        ResponseEntity<JsonNode> rVerified = postForgotPassword(verifiedEmail);

        assertThat(rAdmin.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(rUnverified.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(rVerified.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(rAdmin.getBody().at("/data")).isEqualTo(rVerified.getBody().at("/data"));
        assertThat(rUnverified.getBody().at("/data")).isEqualTo(rVerified.getBody().at("/data"));

        // Only the verified account receives a reset e-mail; no tokens created for unverified users.
        awaitMessageFor(verifiedEmail, "Şifrenizi sıfırlayın");
        assertThat(listMailpitMessages()).hasSize(1);
        assertThat(owner.queryForObject(
                "SELECT count(*) FROM auth_tokens WHERE user_id = ? AND type = 'PASSWORD_RESET'",
                Long.class, unverifiedId)).isZero();
        long adminId = owner.queryForObject("SELECT id FROM users WHERE lower(username) = 'admin'", Long.class);
        assertThat(owner.queryForObject(
                "SELECT count(*) FROM auth_tokens WHERE user_id = ? AND type = 'PASSWORD_RESET'",
                Long.class, adminId)).isZero();

        // 2. Unverified owner signs in, checks profile (email_verified=false), requests confirmation mail.
        clearMailpit();
        String jwt = login(unverifiedEmail, password).getBody().at("/data/token").asText();
        ResponseEntity<JsonNode> profileBefore = get("/api/v1/auth/profile", jwt);
        assertThat(profileBefore.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(profileBefore.getBody().at("/data/email_verified").asBoolean()).isFalse();

        // Unauthenticated POST /auth/email/verification -> 401
        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/email/verification", null, null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        ResponseEntity<JsonNode> reqConfirm = exchange(HttpMethod.POST, "/api/v1/auth/email/verification", jwt, null);
        assertThat(reqConfirm.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(reqConfirm.getBody().at("/data/status").asText()).isEqualTo("CONFIRMATION_SENT");

        JsonNode confirmMail = awaitMessageFor(unverifiedEmail, "E-posta adresinizi doğrulayın");
        String confirmToken = extractToken(CONFIRM_LINK, confirmMail.at("/HTML").asText());
        assertThat(extractToken(CONFIRM_LINK, confirmMail.at("/Text").asText())).isEqualTo(confirmToken);

        // Type confusion: EMAIL_CONFIRM token cannot be used on /verify-email or /reset-password.
        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/verify-email", null,
                Map.of("token", confirmToken, "password", password)).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(postResetPassword(confirmToken, "Brand-New-Pass-1!").getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        // 3. Confirm e-mail UNAUTHENTICATED -> 200 EMAIL_CONFIRMED, does NOT sign in (no token/cookie).
        ResponseEntity<JsonNode> confirmed = exchange(
                HttpMethod.POST, "/api/v1/auth/email/confirm", null, Map.of("token", confirmToken));
        assertThat(confirmed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(confirmed.getBody().at("/data/status").asText()).isEqualTo("EMAIL_CONFIRMED");
        assertThat(confirmed.getBody().at("/data/token").isMissingNode()).isTrue();
        assertThat(confirmed.getHeaders().get(HttpHeaders.SET_COOKIE)).isNull();

        // Profile now reports email_verified=true; requesting confirmation again fails with ALREADY_VERIFIED.
        ResponseEntity<JsonNode> profileAfter = get("/api/v1/auth/profile", jwt);
        assertThat(profileAfter.getBody().at("/data/email_verified").asBoolean()).isTrue();
        ResponseEntity<JsonNode> secondReq = exchange(HttpMethod.POST, "/api/v1/auth/email/verification", jwt, null);
        assertThat(secondReq.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(secondReq.getBody().at("/error/code").asText()).isEqualTo("ALREADY_VERIFIED");

        // 4. Now self-service password reset works end-to-end for this confirmed owner!
        clearMailpit();
        assertThat(postForgotPassword(unverifiedEmail).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        JsonNode resetMail = awaitMessageFor(unverifiedEmail, "Şifrenizi sıfırlayın");
        String resetToken = extractToken(RESET_LINK, resetMail.at("/HTML").asText());

        assertThat(postResetPassword(resetToken, "Confirmed-New-2!").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(login(unverifiedEmail, "Confirmed-New-2!").getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void passwordResetFlagDisablesConfigAndEndpointsEvenWhenSmtpIsConfigured() {
        authProperties.setPasswordResetEnabled(false);

        ResponseEntity<JsonNode> config = get("/api/v1/auth/config", null);
        assertThat(config.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(config.getBody().at("/data/password_reset_enabled").asBoolean()).isFalse();

        ResponseEntity<JsonNode> forgot = postForgotPassword("someone@example.test");
        assertThat(forgot.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(forgot.getBody().at("/error/code").asText()).isEqualTo("PASSWORD_RESET_DISABLED");

        ResponseEntity<JsonNode> resetResp = postResetPassword("some-token", "Strong-Pass-2!");
        assertThat(resetResp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resetResp.getBody().at("/error/code").asText()).isEqualTo("PASSWORD_RESET_DISABLED");
    }

    @Test
    void emailChangeRequiresPasswordCountsLockoutResetsVerificationBurnsTokensAndNotifiesOldAddress()
            throws Exception {
        String suffix = shortId();
        String username = "echg-" + suffix;
        String oldEmail = "old." + suffix + "@example.test";
        String newEmail = "new." + suffix + "@example.test";
        String password = "Change-Pass-1!";

        long userId = createActivatedUser(username, oldEmail, password, "en", null, true);
        String jwt = login(oldEmail, password).getBody().at("/data/token").asText();

        // Seed open PASSWORD_RESET and EMAIL_CONFIRM tokens to verify both are burned on email change.
        String openReset = "open-reset-" + UUID.randomUUID();
        String openConfirm = "open-confirm-" + UUID.randomUUID();
        owner.update(
                "INSERT INTO auth_tokens (user_id, type, token_hash, expires_at) VALUES (?, 'PASSWORD_RESET', ?, ?)",
                userId, AuthTokenService.hash(openReset), Timestamp.from(Instant.now().plus(Duration.ofMinutes(30))));
        owner.update(
                "INSERT INTO auth_tokens (user_id, type, token_hash, expires_at) VALUES (?, 'EMAIL_CONFIRM', ?, ?)",
                userId, AuthTokenService.hash(openConfirm), Timestamp.from(Instant.now().plus(Duration.ofHours(24))));

        // 1. Missing current password -> 400 CURRENT_PASSWORD_REQUIRED
        ResponseEntity<JsonNode> missingPw = exchange(HttpMethod.PUT, "/api/v1/auth/profile", jwt,
                Map.of("username", username, "email", newEmail));
        assertThat(missingPw.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(missingPw.getBody().at("/error/code").asText()).isEqualTo("CURRENT_PASSWORD_REQUIRED");

        // 2. Wrong current password -> 400 INVALID_CURRENT_PASSWORD, 5 tries trigger LOGIN_LOCKED
        for (int i = 0; i < 5; i++) {
            ResponseEntity<JsonNode> wrong = exchange(HttpMethod.PUT, "/api/v1/auth/profile", jwt,
                    Map.of("username", username, "email", newEmail, "current_password", "Wrong-" + i));
            assertThat(wrong.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(wrong.getBody().at("/error/code").asText()).isEqualTo("INVALID_CURRENT_PASSWORD");
        }
        ResponseEntity<JsonNode> lockedUpdate = exchange(HttpMethod.PUT, "/api/v1/auth/profile", jwt,
                Map.of("username", username, "email", newEmail, "current_password", password));
        assertThat(lockedUpdate.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(lockedUpdate.getBody().at("/error/code").asText()).isEqualTo("LOGIN_LOCKED");
        // Shared with /login: sign-in is locked too.
        assertThat(login(oldEmail, password).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

        // Clear lockout and request email change with the right password:
        // current email stays verified and unchanged until the new address is confirmed.
        clearRedisAuthState();
        ResponseEntity<JsonNode> changed = exchange(HttpMethod.PUT, "/api/v1/auth/profile", jwt,
                Map.of("username", username, "email", newEmail, "current_password", password));
        assertThat(changed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(changed.getBody().at("/data/email").asText()).isEqualTo(oldEmail);
        assertThat(changed.getBody().at("/data/email_verified").asBoolean()).isTrue();
        assertThat(changed.getBody().at("/data/email_pending").asText()).isEqualTo(newEmail);

        // Notice sent to OLD address ("change requested" with masked new address) and confirmation link sent to NEW address.
        JsonNode requestedNotice = awaitMessageFor(oldEmail, "E-mail address change requested");
        assertThat(requestedNotice.at("/HTML").asText()).contains("n***@e***.test");
        assertThat(requestedNotice.at("/Text").asText()).contains("n***@e***.test");

        JsonNode confirmChangeMail = awaitMessageFor(newEmail, "Confirm your new e-mail address");
        String changeToken = extractToken(EMAIL_CHANGE_LINK, confirmChangeMail.at("/HTML").asText());
        assertThat(extractToken(EMAIL_CHANGE_LINK, confirmChangeMail.at("/Text").asText())).isEqualTo(changeToken);
        clearMailpit();

        // Confirm the change -> swaps email, marks verified, burns open tokens, notifies old address.
        ResponseEntity<JsonNode> confirmedChange = exchange(
                HttpMethod.POST, "/api/v1/auth/email/change/confirm", null, Map.of("token", changeToken));
        assertThat(confirmedChange.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(confirmedChange.getBody().at("/data/status").asText()).isEqualTo("EMAIL_CHANGED");

        ResponseEntity<JsonNode> profileAfterConfirm = get("/api/v1/auth/profile", jwt);
        assertThat(profileAfterConfirm.getBody().at("/data/email").asText()).isEqualTo(newEmail);
        assertThat(profileAfterConfirm.getBody().at("/data/email_verified").asBoolean()).isTrue();
        assertThat(profileAfterConfirm.getBody().at("/data/email_pending").isNull()).isTrue();

        // All open tokens were burned in PostgreSQL.
        assertThat(owner.queryForObject(
                "SELECT count(*) FROM auth_tokens WHERE user_id = ? AND used_at IS NULL",
                Long.class, userId)).isZero();

        // The (now burned) reset and confirmation links mailed before the change no longer work.
        ResponseEntity<JsonNode> staleReset = postResetPassword(openReset, "Burned-Pass-2!");
        assertThat(staleReset.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(staleReset.getBody().at("/error/code").asText()).isEqualTo("INVALID_TOKEN");

        ResponseEntity<JsonNode> staleConfirm = exchange(
                HttpMethod.POST, "/api/v1/auth/email/confirm", null, Map.of("token", openConfirm));
        assertThat(staleConfirm.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(staleConfirm.getBody().at("/error/code").asText()).isEqualTo("ALREADY_VERIFIED");

        // Async security notice sent to the OLD e-mail address with masked new address.
        JsonNode notice = awaitMessageFor(oldEmail, "Your e-mail address was changed");
        assertThat(notice.at("/HTML").asText()).contains("n***@e***.test");
        assertThat(notice.at("/Text").asText()).contains("n***@e***.test");
    }

    @Test
    void confirmationLinkIsBoundToTheAddressItWasSentTo() throws Exception {
        String suffix = shortId();
        String username = "bind-" + suffix;
        String addressA = "a." + suffix + "@example.test";
        String addressB = "b." + suffix + "@example.test";
        String password = "Bind-Pass-1!";
        long userId = createActivatedUser(username, addressA, password, "en", null, false);
        String jwt = login(addressA, password).getBody().at("/data/token").asText();

        // Move account to unverified address B, then ask for a link: it is mailed to B and bound to B.
        owner.update("UPDATE users SET email = ?, email_verified_at = NULL WHERE id = ?", addressB, userId);
        clearMailpit();
        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/email/verification", jwt, null).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);
        String tokenForB = extractToken(CONFIRM_LINK,
                awaitMessageFor(addressB, "Confirm your e-mail").at("/HTML").asText());

        // A stale writer puts the old address back (what an unlocked, outdated profile snapshot could do).
        owner.update("UPDATE users SET email = ? WHERE id = ?", addressA, userId);

        ResponseEntity<JsonNode> confirmA = exchange(
                HttpMethod.POST, "/api/v1/auth/email/confirm", null, Map.of("token", tokenForB));
        assertThat(confirmA.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(confirmA.getBody().at("/error/code").asText()).isEqualTo("INVALID_TOKEN");
        assertThat(owner.queryForObject(
                "SELECT email_verified_at FROM users WHERE id = ?", Object.class, userId)).isNull();
    }

    @Test
    void emailsAreAsciiOnlyNormalizedAndCaseOnlyChangesAreTheSameAddress() throws Exception {
        String suffix = shortId();
        String username = "pol-" + suffix;
        String email = "pol." + suffix + "@example.test";
        String password = "Policy-Pass-1!";
        long userId = createActivatedUser(username, email, password, "en", null, true);
        String jwt = login(email, password).getBody().at("/data/token").asText();
        String lookalike = "pol." + suffix + "@exampl\u0130.test";

        // Every e-mail input refuses the lookalike with 400 INVALID_EMAIL.
        assertThat(exchange(HttpMethod.PUT, "/api/v1/auth/profile", jwt,
                Map.of("username", username, "email", lookalike, "current_password", password)).getBody()
                .at("/error/code").asText()).isEqualTo("INVALID_EMAIL");
        assertThat(postForgotPassword(lookalike).getBody().at("/error/code").asText()).isEqualTo("INVALID_EMAIL");
        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/resend-verification", null,
                Map.of("email", lookalike)).getBody().at("/error/code").asText()).isEqualTo("INVALID_EMAIL");
        assertThat(exchange(HttpMethod.POST, "/api/v1/auth/register", null, Map.of(
                "username", "pol2-" + suffix, "email", lookalike, "password", "Policy-Pass-1!",
                "account_type", "PERSONAL")).getBody().at("/error/code").asText()).isEqualTo("INVALID_EMAIL");
        String adminJwt = login("admin", ADMIN_PASSWORD).getBody().at("/data/token").asText();
        assertThat(exchange(HttpMethod.POST, "/api/v1/platform/users", adminJwt, Map.of(
                "username", "pol3-" + suffix, "email", lookalike, "role", "VIEWER", "password", "Policy-Pass-1!"))
                .getBody().at("/error/code").asText()).isEqualTo("INVALID_EMAIL");
        assertThat(owner.queryForObject("SELECT email FROM users WHERE id = ?", String.class, userId))
                .isEqualTo(email);

        // A case-only edit is the same address: no password, still verified, stored normalized.
        ResponseEntity<JsonNode> caseOnly = exchange(HttpMethod.PUT, "/api/v1/auth/profile", jwt,
                Map.of("username", username, "email", email.toUpperCase(java.util.Locale.ROOT)));
        assertThat(caseOnly.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(caseOnly.getBody().at("/data/email").asText()).isEqualTo(email);
        assertThat(caseOnly.getBody().at("/data/email_verified").asBoolean()).isTrue();
        assertThat(owner.queryForObject("SELECT email FROM users WHERE id = ?", String.class, userId))
                .isEqualTo(email);

        // A new address is stored lower-cased as pending_email until confirmed.
        String mixed = "New." + suffix + "@Example.TEST";
        ResponseEntity<JsonNode> changed = exchange(HttpMethod.PUT, "/api/v1/auth/profile", jwt,
                Map.of("username", username, "email", mixed, "current_password", password));
        assertThat(changed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(owner.queryForObject("SELECT email FROM users WHERE id = ?", String.class, userId))
                .isEqualTo(email);
        assertThat(owner.queryForObject("SELECT pending_email FROM users WHERE id = ?", String.class, userId))
                .isEqualTo(mixed.toLowerCase(java.util.Locale.ROOT));
    }

    @Test
    void changePasswordWrongCurrentPasswordCountsTowardTheSharedLockout() {
        String suffix = shortId();
        String email = "lock." + suffix + "@example.test";
        String password = "Lock-Pass-1!";
        createActivatedUser("lock-" + suffix, email, password, "en", null, true);
        String jwt = login(email, password).getBody().at("/data/token").asText();

        for (int i = 0; i < 5; i++) {
            ResponseEntity<JsonNode> wrong = exchange(HttpMethod.PUT, "/api/v1/auth/password", jwt,
                    Map.of("current_password", "Wrong-" + i, "new_password", "Another-New-1!"));
            assertThat(wrong.getBody().at("/error/code").asText()).isEqualTo("INVALID_CURRENT_PASSWORD");
        }
        ResponseEntity<JsonNode> locked = exchange(HttpMethod.PUT, "/api/v1/auth/password", jwt,
                Map.of("current_password", password, "new_password", "Another-New-1!"));
        assertThat(locked.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(locked.getBody().at("/error/code").asText()).isEqualTo("LOGIN_LOCKED");
        assertThat(login(email, password).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void passwordChangesAndAdminResetsBurnOpenPasswordResetTokens() {
        String suffix = shortId();
        String email = "burn." + suffix + "@example.test";
        String pass1 = "Initial-Pass-1!";
        String pass2 = "Updated-Pass-2!";
        long userId = createActivatedUser("burn-" + suffix, email, pass1, "en", null, true);

        // 1. Self password change burns open PASSWORD_RESET token.
        String token1 = "burn-self-" + UUID.randomUUID();
        owner.update(
                "INSERT INTO auth_tokens (user_id, type, token_hash, expires_at) VALUES (?, 'PASSWORD_RESET', ?, ?)",
                userId, AuthTokenService.hash(token1), Timestamp.from(Instant.now().plus(Duration.ofMinutes(30))));

        String jwt = login(email, pass1).getBody().at("/data/token").asText();
        ResponseEntity<JsonNode> changed = exchange(HttpMethod.PUT, "/api/v1/auth/password", jwt,
                Map.of("current_password", pass1, "new_password", pass2));
        assertThat(changed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(owner.queryForObject(
                "SELECT used_at FROM auth_tokens WHERE token_hash = ?", Object.class, AuthTokenService.hash(token1)))
                .isNotNull();

        // 2. Admin password reset burns open PASSWORD_RESET token.
        String token2 = "burn-admin-" + UUID.randomUUID();
        owner.update(
                "INSERT INTO auth_tokens (user_id, type, token_hash, expires_at) VALUES (?, 'PASSWORD_RESET', ?, ?)",
                userId, AuthTokenService.hash(token2), Timestamp.from(Instant.now().plus(Duration.ofMinutes(30))));

        String adminJwt = login("admin", ADMIN_PASSWORD).getBody().at("/data/token").asText();
        ResponseEntity<JsonNode> adminReset = exchange(
                HttpMethod.POST, "/api/v1/platform/users/" + userId + "/reset-password", adminJwt,
                Map.of("password", "Admin-Temp-3!"));
        assertThat(adminReset.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(owner.queryForObject(
                "SELECT used_at FROM auth_tokens WHERE token_hash = ?", Object.class, AuthTokenService.hash(token2)))
                .isNotNull();
    }

    @Test
    void resetAndChangePasswordFailClosedWith503AndRollBackWhenSessionRevocationFails() throws Exception {
        String suffix = shortId();
        String email = "fc." + suffix + "@example.test";
        String originalPassword = "Original-Pass-1!";
        long userId = createActivatedUser("fc-" + suffix, email, originalPassword, "en", null, true);

        // Request a valid reset token via Mailpit.
        assertThat(postForgotPassword(email).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        JsonNode resetMail = awaitMessageFor(email, "Reset your password");
        String token = extractToken(RESET_LINK, resetMail.at("/HTML").asText());
        clearMailpit();

        // Simulate Redis outage during session revocation.
        doThrow(new ServiceUnavailableException("Session service is temporarily unavailable", "SERVICE_UNAVAILABLE"))
                .when(refreshTokenStore).revokeAllStrict(userId);

        // 1. Reset fails closed with 503: password unchanged, token NOT consumed, no confirmation mail.
        ResponseEntity<JsonNode> failedReset = postResetPassword(token, "New-Attempt-2!");
        assertThat(failedReset.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(failedReset.getBody().at("/error/code").asText()).isEqualTo("SERVICE_UNAVAILABLE");
        assertThat(owner.queryForObject(
                "SELECT used_at FROM auth_tokens WHERE token_hash = ?", Object.class, AuthTokenService.hash(token)))
                .isNull();
        assertThat(login(email, originalPassword).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(login(email, "New-Attempt-2!").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(listMailpitMessages()).isEmpty();

        // 2. Authenticated changePassword also fails closed with 503 and rolls back password update.
        String jwt = login(email, originalPassword).getBody().at("/data/token").asText();
        ResponseEntity<JsonNode> failedChange = exchange(HttpMethod.PUT, "/api/v1/auth/password", jwt,
                Map.of("current_password", originalPassword, "new_password", "Changed-Attempt-3!"));
        assertThat(failedChange.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(login(email, originalPassword).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(login(email, "Changed-Attempt-3!").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // 3. Once Redis recovers, the unconsumed reset token succeeds cleanly.
        reset(refreshTokenStore);
        assertThat(postResetPassword(token, "Recovered-Pass-4!").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(login(email, "Recovered-Pass-4!").getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void resetBurnsTokenOutsideTransactionWhenUserBecomesIneligible() throws Exception {
        String suffix = shortId();
        String email = "inel." + suffix + "@example.test";
        long userId = createActivatedUser("inel-" + suffix, email, "Initial-Pass-1!", "en", null, true);

        assertThat(postForgotPassword(email).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        JsonNode resetMail = awaitMessageFor(email, "Reset your password");
        String token = extractToken(RESET_LINK, resetMail.at("/HTML").asText());

        // Account becomes ineligible (e.g. email_verified_at cleared) before token is submitted.
        owner.update("UPDATE users SET email_verified_at = NULL WHERE id = ?", userId);

        ResponseEntity<JsonNode> rejected = postResetPassword(token, "Should-Fail-2!");
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(rejected.getBody().at("/error/code").asText()).isEqualTo("INVALID_TOKEN");

        // Burn actually committed (not rolled back with the thrown exception).
        assertThat(owner.queryForObject(
                "SELECT used_at FROM auth_tokens WHERE token_hash = ?", Object.class, AuthTokenService.hash(token)))
                .isNotNull();
    }

    @Test
    void oversizedTokenPayloadsAreRejectedWith422() {
        String huge = "a".repeat(300);

        ResponseEntity<JsonNode> resetOversized = postResetPassword(huge, "Valid-Pass-1!");
        assertThat(resetOversized.getStatusCode().value()).isEqualTo(422);
        assertThat(resetOversized.getBody().at("/error/code").asText()).isEqualTo("VALIDATION_FAILED");

        ResponseEntity<JsonNode> verifyOversized = exchange(HttpMethod.POST, "/api/v1/auth/verify-email", null,
                Map.of("token", huge, "password", "Valid-Pass-1!"));
        assertThat(verifyOversized.getStatusCode().value()).isEqualTo(422);

        ResponseEntity<JsonNode> confirmOversized = exchange(HttpMethod.POST, "/api/v1/auth/email/confirm", null,
                Map.of("token", huge));
        assertThat(confirmOversized.getStatusCode().value()).isEqualTo(422);
    }

    @Test
    void registrationVerificationAndAlreadyRegisteredEndToEndViaMailpit() throws Exception {
        String suffix = shortId();
        String username = "mreg-" + suffix;
        String email = "mailreg." + suffix + "@example.test";
        String password = "Strong-Pass-1!";

        ResponseEntity<JsonNode> config = get("/api/v1/auth/config", null);
        assertThat(config.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(config.getBody().at("/data/registration_enabled").asBoolean()).isTrue();
        assertThat(config.getBody().at("/data/password_reset_enabled").asBoolean()).isTrue();

        ResponseEntity<JsonNode> registered = exchange(HttpMethod.POST, "/api/v1/auth/register", null, Map.of(
                "username", username,
                "email", email,
                "password", password,
                "account_type", "PERSONAL",
                "workspace_name", "Mailpit Space " + suffix,
                "locale", "tr"));
        assertThat(registered.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        long userId = owner.queryForObject("SELECT id FROM users WHERE lower(username) = lower(?)", Long.class, username);
        createdUsers.add(userId);

        JsonNode verifyMail = awaitMessageFor(email, "E-posta adresinizi doğrulayın");
        String token = extractToken(VERIFY_LINK, verifyMail.at("/HTML").asText());
        assertThat(extractToken(VERIFY_LINK, verifyMail.at("/Text").asText())).isEqualTo(token);

        ResponseEntity<JsonNode> verified = exchange(HttpMethod.POST, "/api/v1/auth/verify-email", null,
                Map.of("token", token, "password", password));
        assertThat(verified.getStatusCode()).isEqualTo(HttpStatus.OK);
        String jwt = verified.getBody().at("/data/token").asText();

        ResponseEntity<JsonNode> workspaces = get("/api/v1/workspaces", jwt);
        assertThat(workspaces.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(workspaces.getBody().at("/data")).hasSize(1);
        JsonNode ws = workspaces.getBody().at("/data/0");
        createdWorkspaces.add(ws.at("/id").asLong());
        assertThat(ws.at("/name").asText()).isEqualTo("Mailpit Space " + suffix);
        assertThat(ws.at("/role").asText()).isEqualTo("OWNER");
        assertThat(ws.at("/projects/0/name").asText()).isEqualTo("Genel");

        // Re-registering the already-activated e-mail returns identical 202 and sends "already registered" mail.
        ResponseEntity<JsonNode> duplicate = exchange(HttpMethod.POST, "/api/v1/auth/register", null, Map.of(
                "username", "other-" + suffix,
                "email", email,
                "password", password,
                "account_type", "PERSONAL",
                "workspace_name", "Other",
                "locale", "tr"));
        assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(duplicate.getBody().at("/data")).isEqualTo(registered.getBody().at("/data"));

        JsonNode alreadyMail = awaitMessageFor(email, "Bu e-posta ile zaten bir hesap var");
        assertThat(alreadyMail.at("/HTML").asText()).contains("http://localhost:3000/forgot-password");
    }

    @Test
    void unknownManagedPasswordlessAndPendingAccountsReturnIdentical202AndReceiveNoMail() throws Exception {
        String suffix = shortId();
        String unknownEmail = "unknown." + suffix + "@example.test";
        String managedEmail = "managed." + suffix + "@example.test";
        String googleOnlyEmail = "google." + suffix + "@example.test";
        String pendingEmail = "pending." + suffix + "@example.test";
        String eligibleEmail = "eligible." + suffix + "@example.test";

        // Managed company staff account (managed_by_workspace_id = 1)
        long managedId = createActivatedUser("mng-" + suffix, managedEmail, "Staff-Pass-1!", "tr", 1L, true);
        // Passwordless Google-only account (password = NULL)
        long googleId = createActivatedUser("ggl-" + suffix, googleOnlyEmail, null, "en", null, true);
        // Unverified pending account (activated_at = NULL)
        long pendingId = createPendingUser("pnd-" + suffix, pendingEmail, "Pending-Pass-1!", "tr");
        // Eligible self-registered activated + verified account
        createActivatedUser("elg-" + suffix, eligibleEmail, "Eligible-Pass-1!", "tr", null, true);

        ResponseEntity<JsonNode> rUnknown = postForgotPassword(unknownEmail);
        ResponseEntity<JsonNode> rManaged = postForgotPassword(managedEmail);
        ResponseEntity<JsonNode> rGoogle = postForgotPassword(googleOnlyEmail);
        ResponseEntity<JsonNode> rPending = postForgotPassword(pendingEmail);
        ResponseEntity<JsonNode> rEligible = postForgotPassword(eligibleEmail);

        assertThat(rUnknown.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(rManaged.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(rGoogle.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(rPending.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(rEligible.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        // Identical response bodies for every branch.
        JsonNode expectedData = rEligible.getBody().at("/data");
        assertThat(rUnknown.getBody().at("/data")).isEqualTo(expectedData);
        assertThat(rManaged.getBody().at("/data")).isEqualTo(expectedData);
        assertThat(rGoogle.getBody().at("/data")).isEqualTo(expectedData);
        assertThat(rPending.getBody().at("/data")).isEqualTo(expectedData);

        // Wait until the eligible mail arrives; by then any ineligible mail would also have been queued.
        awaitMessageFor(eligibleEmail, "Şifrenizi sıfırlayın");
        // Brief settle check: still only the single eligible e-mail in Mailpit.
        assertThat(listMailpitMessages()).hasSize(1);
        assertThat(owner.queryForObject(
                "SELECT count(*) FROM auth_tokens WHERE user_id IN (?, ?, ?) AND type = 'PASSWORD_RESET'",
                Long.class, managedId, googleId, pendingId)).isZero();
    }

    @Test
    void tokenSingleUseExpiryTypeConfusionAndPerTokenAttemptCap() throws Exception {
        String suffix = shortId();
        String email = "tok." + suffix + "@example.test";
        long userId = createActivatedUser("tok-" + suffix, email, "Initial-Pass-1!", "tr", null, true);

        // 1. Type confusion: an EMAIL_VERIFY token cannot be used on /reset-password.
        String verifyToken = "verify-raw-token-" + UUID.randomUUID();
        owner.update(
                "INSERT INTO auth_tokens (user_id, type, token_hash, expires_at) VALUES (?, 'EMAIL_VERIFY', ?, ?)",
                userId, AuthTokenService.hash(verifyToken), Timestamp.from(Instant.now().plus(Duration.ofHours(24))));
        ResponseEntity<JsonNode> confused = postResetPassword(verifyToken, "Brand-New-Pass-1!");
        assertThat(confused.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(confused.getBody().at("/error/code").asText()).isEqualTo("INVALID_TOKEN");
        assertThat(owner.queryForObject(
                "SELECT used_at FROM auth_tokens WHERE token_hash = ?", Object.class, AuthTokenService.hash(verifyToken)))
                .isNull();

        // 2. Expired PASSWORD_RESET token -> 400 TOKEN_EXPIRED.
        String expiredToken = "expired-reset-" + UUID.randomUUID();
        owner.update(
                "INSERT INTO auth_tokens (user_id, type, token_hash, expires_at) VALUES (?, 'PASSWORD_RESET', ?, ?)",
                userId, AuthTokenService.hash(expiredToken), Timestamp.from(Instant.now().minus(Duration.ofMinutes(5))));
        ResponseEntity<JsonNode> expiredResp = postResetPassword(expiredToken, "Brand-New-Pass-1!");
        assertThat(expiredResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(expiredResp.getBody().at("/error/code").asText()).isEqualTo("TOKEN_EXPIRED");

        // 3. PasswordPolicy validation (short + >72-byte Turkish) + per-token attempt cap (5 burns token).
        assertThat(postForgotPassword(email).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        JsonNode resetMail = awaitMessageFor(email, "Şifrenizi sıfırlayın");
        String realToken = extractToken(RESET_LINK, resetMail.at("/HTML").asText());

        ResponseEntity<JsonNode> tooShort = postResetPassword(realToken, "short");
        assertThat(tooShort.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(tooShort.getBody().at("/error/code").asText()).isEqualTo("PASSWORD_TOO_SHORT");

        ResponseEntity<JsonNode> tooLong = postResetPassword(realToken, "ş".repeat(40));
        assertThat(tooLong.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(tooLong.getBody().at("/error/code").asText()).isEqualTo("PASSWORD_TOO_LONG");

        // Remaining 3 bad attempts exhaust maxAttempts (5) and burn the token.
        for (int i = 0; i < 3; i++) {
            assertThat(postResetPassword(realToken, "tiny").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        }
        ResponseEntity<JsonNode> burned = postResetPassword(realToken, "Valid-Password-1!");
        assertThat(burned.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(burned.getBody().at("/error/code").asText()).isEqualTo("INVALID_TOKEN");
        assertThat(owner.queryForObject(
                "SELECT used_at FROM auth_tokens WHERE token_hash = ?", Object.class, AuthTokenService.hash(realToken)))
                .as("the per-token attempt cap burns the token in the database").isNotNull();

        // 4. Issuing a fresh token invalidates older open tokens (worker preserves issue semantics),
        //    succeeds once, and replay fails with INVALID_TOKEN.
        clearMailpit();
        assertThat(postForgotPassword(email).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        JsonNode secondMail = awaitMessageFor(email, "Şifrenizi sıfırlayın");
        String secondToken = extractToken(RESET_LINK, secondMail.at("/HTML").asText());

        clearMailpit();
        assertThat(postForgotPassword(email).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        JsonNode thirdMail = awaitMessageFor(email, "Şifrenizi sıfırlayın");
        String thirdToken = extractToken(RESET_LINK, thirdMail.at("/HTML").asText());

        // Second token was invalidated when third token was issued by the worker.
        assertThat(postResetPassword(secondToken, "Valid-Password-2!").getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        assertThat(postResetPassword(thirdToken, "Valid-Password-2!").getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<JsonNode> replay = postResetPassword(thirdToken, "Valid-Password-3!");
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(replay.getBody().at("/error/code").asText()).isEqualTo("INVALID_TOKEN");
    }

    @Test
    void forgotPasswordEnforcesPerAddressAndPerIpRateLimits() {
        String email = "rl." + shortId() + "@example.test";
        for (int i = 0; i < 3; i++) {
            assertThat(postForgotPassword(email).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        }
        ResponseEntity<JsonNode> fourthForEmail = postForgotPassword(email);
        assertThat(fourthForEmail.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(fourthForEmail.getBody().at("/error/code").asText()).isEqualTo("RATE_LIMITED");
        assertThat(fourthForEmail.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isNotBlank();

        // Different e-mail addresses from the same IP hit the 10/hour per-IP cap (4 IP hits already
        // counted above, including the 4th request rejected by the per-address cap -> 6 more = 10).
        for (int i = 0; i < 6; i++) {
            assertThat(postForgotPassword("rl-ip-" + i + "." + shortId() + "@example.test").getStatusCode())
                    .isEqualTo(HttpStatus.ACCEPTED);
        }
        ResponseEntity<JsonNode> eleventhFromIp = postForgotPassword("rl-ip-over." + shortId() + "@example.test");
        assertThat(eleventhFromIp.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(eleventhFromIp.getBody().at("/error/code").asText()).isEqualTo("RATE_LIMITED");
    }

    private long createActivatedUser(
            String username, String email, String rawPassword, String locale, Long managedByWs, boolean emailVerified) {
        String encoded = rawPassword == null ? null : passwordEncoder.encode(rawPassword);
        long id = owner.queryForObject(
                """
                INSERT INTO users (username, password, email, role, platform_admin, must_change_password,
                                   created_at, activated_at, email_verified_at, locale, managed_by_workspace_id)
                VALUES (?, ?, ?, 'VIEWER', FALSE, FALSE, now(), now(), ?, ?, ?)
                RETURNING id
                """,
                Long.class,
                username, encoded, email,
                emailVerified ? Timestamp.from(Instant.now()) : null,
                locale, managedByWs);
        createdUsers.add(id);
        return id;
    }

    private long createPendingUser(String username, String email, String rawPassword, String locale) {
        String encoded = passwordEncoder.encode(rawPassword);
        long id = owner.queryForObject(
                """
                INSERT INTO users (username, password, email, role, platform_admin, must_change_password,
                                   created_at, activated_at, email_verified_at, locale, managed_by_workspace_id)
                VALUES (?, ?, ?, 'VIEWER', FALSE, FALSE, now(), NULL, NULL, ?, NULL)
                RETURNING id
                """,
                Long.class, username, encoded, email, locale);
        createdUsers.add(id);
        return id;
    }

    private ResponseEntity<JsonNode> postForgotPassword(String email) {
        return exchange(HttpMethod.POST, "/api/v1/auth/forgot-password", null, Map.of("email", email));
    }

    private ResponseEntity<JsonNode> postResetPassword(String token, String newPassword) {
        return exchange(HttpMethod.POST, "/api/v1/auth/reset-password", null,
                Map.of("token", token, "new_password", newPassword));
    }

    private JsonNode awaitMessageFor(String recipient, String expectedSubjectFragment) {
        final JsonNode[] found = new JsonNode[1];
        await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(100)).until(() -> {
            for (JsonNode summary : listMailpitMessages()) {
                boolean toMatches = false;
                for (JsonNode to : summary.at("/To")) {
                    if (recipient.equalsIgnoreCase(to.at("/Address").asText())) {
                        toMatches = true;
                        break;
                    }
                }
                if (toMatches && summary.at("/Subject").asText().contains(expectedSubjectFragment)) {
                    found[0] = getMailpitMessage(summary.at("/ID").asText());
                    return true;
                }
            }
            return false;
        });
        return found[0];
    }

    private List<JsonNode> listMailpitMessages() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(mailpitApi("/api/v1/messages"))).GET().build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).isEqualTo(200);
        JsonNode root = JSON.readTree(resp.body());
        List<JsonNode> list = new ArrayList<>();
        root.at("/messages").forEach(list::add);
        return list;
    }

    private JsonNode getMailpitMessage(String id) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(mailpitApi("/api/v1/message/" + id))).GET().build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).isEqualTo(200);
        return JSON.readTree(resp.body());
    }

    private void clearMailpit() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(mailpitApi("/api/v1/messages"))).DELETE().build();
        HTTP.send(req, HttpResponse.BodyHandlers.discarding());
    }

    private static String mailpitApi(String path) {
        return "http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025) + path;
    }

    private static String extractToken(Pattern pattern, String content) {
        Matcher matcher = pattern.matcher(content);
        assertThat(matcher.find()).as("Expected link matching %s in message body", pattern).isTrue();
        return matcher.group(1);
    }

    private static String extractRefreshCookie(ResponseEntity<JsonNode> response) {
        List<String> cookies = response.getHeaders().get(HttpHeaders.SET_COOKIE);
        if (cookies == null) {
            return "";
        }
        return cookies.stream()
                .filter(c -> c.startsWith("faultlens_refresh="))
                .map(c -> c.split(";", 2)[0])
                .findFirst()
                .orElse("");
    }

    private void clearRedisAuthState() {
        for (String pattern : List.of(
                "faultlens:auth-rate:*",
                "faultlens:auth:reserved-username:*",
                "faultlens:login-failures:*",
                "faultlens:refresh:*",
                "faultlens:refresh-user:*")) {
            Set<String> keys = redis.keys(pattern);
            if (keys != null && !keys.isEmpty()) {
                redis.delete(keys);
            }
        }
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
