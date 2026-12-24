package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;

import com.faultlens.api.security.JwtService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;

/**
 * Username-or-e-mail sign-in, shared per-account lockout, passwordless accounts and constant-work
 * BCrypt verification on unknown accounts (P11 / 12).
 */
class LoginIdentifierIT extends AbstractIntegrationTest {
    @MockitoSpyBean
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtService jwtService;

    private final JdbcTemplate owner = ownerJdbc();
    private final List<Long> createdUsers = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        createdUsers.forEach(id -> owner.update("DELETE FROM users WHERE id = ?", id));
        createdUsers.clear();
    }

    @Test
    void signsInByUsernameEmailAndUpperCaseEmail() {
        String suffix = shortId();
        String username = "ident-" + suffix;
        String email = "ident." + suffix + "@example.test";
        long userId = createUser(username, email, "Pass-Word-1!");

        for (String identifier : List.of(username, email, email.toUpperCase(java.util.Locale.ROOT))) {
            ResponseEntity<JsonNode> response = login(identifier, "Pass-Word-1!");
            assertThat(response.getStatusCode()).as("login with %s", identifier).isEqualTo(HttpStatus.OK);
            String token = response.getBody().at("/data/token").asText();
            var claims = jwtService.parse(token);
            assertThat(claims.getSubject()).isEqualTo(Long.toString(userId));
            assertThat(claims.get("username", String.class)).isEqualTo(username);
        }
    }

    @Test
    void threeUsernameAttemptsPlusTwoEmailAttemptsLockTheAccount() {
        String suffix = shortId();
        String username = "mixlock-" + suffix;
        String email = "mixlock." + suffix + "@example.test";
        createUser(username, email, "Right-Pass-1!");

        for (int i = 0; i < 3; i++) {
            assertThat(login(username, "wrong-u-" + i).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        }
        for (int i = 0; i < 2; i++) {
            assertThat(login(email.toUpperCase(java.util.Locale.ROOT), "wrong-e-" + i).getStatusCode())
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
        }

        // Now locked for both username and e-mail, even with the right password.
        for (String identifier : List.of(username, email)) {
            ResponseEntity<JsonNode> locked = login(identifier, "Right-Pass-1!");
            assertThat(locked.getStatusCode()).as("locked for %s", identifier)
                    .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            assertThat(locked.getBody().at("/error/code").asText()).isEqualTo("LOGIN_LOCKED");
            assertThat(locked.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("900");
        }
    }

    @Test
    void passwordlessGoogleAccountCannotSignInWithPasswordAndUsesSameError() {
        String suffix = shortId();
        String username = "google-" + suffix;
        String email = "google." + suffix + "@example.test";
        long userId = owner.queryForObject(
                "INSERT INTO users (username, password, email, role, activated_at) "
                        + "VALUES (?, NULL, ?, 'VIEWER', now()) RETURNING id",
                Long.class, username, email);
        createdUsers.add(userId);
        owner.update("INSERT INTO user_identities (user_id, provider, subject, email) VALUES (?, 'google', ?, ?)",
                userId, "sub-" + suffix, email);

        clearInvocations(passwordEncoder);
        ResponseEntity<JsonNode> byEmail = login(email, "any-password-1");
        assertThat(byEmail.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(byEmail.getBody().at("/error/code").asText()).isEqualTo("AUTH_FAILED");
        assertThat(byEmail.getBody().at("/error/message").asText()).isEqualTo("Invalid username or password");
        verify(passwordEncoder).matches(eq("any-password-1"), argThat(h -> h != null && h.startsWith("$2a$")));

        ResponseEntity<JsonNode> byUsername = login(username, "any-password-2");
        assertThat(byUsername.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(byUsername.getBody().at("/error/code").asText()).isEqualTo("AUTH_FAILED");
        assertThat(byUsername.getBody().at("/error/message").asText()).isEqualTo("Invalid username or password");
    }

    @Test
    void unknownUserStillRunsBcryptAndReturnsSameError() {
        String unknown = "nobody-" + shortId() + "@example.test";

        clearInvocations(passwordEncoder);
        ResponseEntity<JsonNode> response = login(unknown, "guess-password-1");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody().at("/error/code").asText()).isEqualTo("AUTH_FAILED");
        assertThat(response.getBody().at("/error/message").asText()).isEqualTo("Invalid username or password");
        verify(passwordEncoder).matches(eq("guess-password-1"), argThat(h -> h != null && h.startsWith("$2a$")));

        // 4 more failures lock the unknown identifier too so lock timing does not enumerate accounts.
        for (int i = 0; i < 4; i++) {
            assertThat(login(unknown, "guess-" + i).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        }
        assertThat(login(unknown.toUpperCase(java.util.Locale.ROOT), "guess-5").getStatusCode())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void neverActivatedAccountAlwaysReturns401EvenWithTheMatchingPassword() {
        String suffix = shortId();
        String username = "unver-" + suffix;
        String email = "unver." + suffix + "@example.test";
        long userId = owner.queryForObject(
                "INSERT INTO users (username, password, email, role, activated_at) "
                        + "VALUES (?, ?, ?, 'VIEWER', NULL) RETURNING id",
                Long.class, username, passwordEncoder.encode("Pending-Pass-1!"), email);
        createdUsers.add(userId);

        // Wrong password on never-activated account -> 401 AUTH_FAILED (same as unknown/reserved username).
        ResponseEntity<JsonNode> wrongPass = login(username, "Wrong-Pass-1!");
        assertThat(wrongPass.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(wrongPass.getBody().at("/error/code").asText()).isEqualTo("AUTH_FAILED");
        assertThat(wrongPass.getBody().at("/error/message").asText()).isEqualTo("Invalid username or password");

        // Correct password on a never-activated account -> the very same 401 (no "not verified" oracle).
        ResponseEntity<JsonNode> rightPass = login(username, "Pending-Pass-1!");
        assertThat(rightPass.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(rightPass.getBody().at("/error/code").asText()).isEqualTo("AUTH_FAILED");
        assertThat(rightPass.getBody().at("/error/message").asText()).isEqualTo("Invalid username or password");
    }

    @Test
    void preventsIdentifierTakeoverViaEmailCollisionAndEnforcesUsernameRules() {
        String suffix = shortId();
        String aliceLegacyUsername = "alice-" + suffix + "@corp.test";
        long aliceId = owner.queryForObject(
                "INSERT INTO users (username, password, email, role, activated_at) "
                        + "VALUES (?, ?, NULL, 'VIEWER', now()) RETURNING id",
                Long.class, aliceLegacyUsername, passwordEncoder.encode("Alice-Pass-1!"));
        createdUsers.add(aliceId);

        // Creating a new user with '@' in username is rejected by DTO validation (A5 rule).
        ResponseEntity<JsonNode> invalidCreate = exchange(HttpMethod.POST, "/api/v1/platform/users", adminToken(),
                Map.of("username", "evil-" + suffix + "@corp.test", "role", "VIEWER", "password", "Mallory-Pass-1!"));
        assertThat(invalidCreate.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);

        // Creating a new user whose email collides with Alice's legacy username is refused.
        ResponseEntity<JsonNode> createWithAlicesUsernameAsEmail = exchange(HttpMethod.POST, "/api/v1/platform/users",
                adminToken(), Map.of("username", "mallory-" + suffix, "email", aliceLegacyUsername.toUpperCase(java.util.Locale.ROOT),
                        "role", "VIEWER", "password", "Mallory-Pass-1!"));
        assertThat(createWithAlicesUsernameAsEmail.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(createWithAlicesUsernameAsEmail.getBody().at("/error/code").asText()).isEqualTo("EMAIL_TAKEN");

        // Mixed-case A5 username is normalized to lower-case on create.
        String malloryMixed = "Mallory." + suffix;
        String malloryLower = malloryMixed.toLowerCase(java.util.Locale.ROOT);
        ResponseEntity<JsonNode> malloryCreated = exchange(HttpMethod.POST, "/api/v1/platform/users", adminToken(),
                Map.of("username", malloryMixed, "role", "VIEWER", "password", "Mallory-Pass-1!"));
        assertThat(malloryCreated.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        createdUsers.add(malloryCreated.getBody().at("/data/id").asLong());
        assertThat(malloryCreated.getBody().at("/data/username").asText()).isEqualTo(malloryLower);

        String malloryRestricted = login(malloryLower, "Mallory-Pass-1!").getBody().at("/data/token").asText();
        String malloryToken = exchange(HttpMethod.PUT, "/api/v1/auth/password", malloryRestricted,
                Map.of("current_password", "Mallory-Pass-1!", "new_password", "Mallory-Pass-2!"))
                .getBody().at("/data/token").asText();

        // Takeover attempt: Mallory tries to set her email to Alice's legacy username -> refused (409 EMAIL_TAKEN).
        ResponseEntity<JsonNode> takeover = exchange(HttpMethod.PUT, "/api/v1/auth/profile", malloryToken,
                Map.of("username", malloryLower, "email", aliceLegacyUsername.toUpperCase(java.util.Locale.ROOT),
                        "current_password", "Mallory-Pass-2!"));
        assertThat(takeover.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(takeover.getBody().at("/error/code").asText()).isEqualTo("EMAIL_TAKEN");

        // Invalid email format on profile update is rejected by @Email.
        ResponseEntity<JsonNode> badEmail = exchange(HttpMethod.PUT, "/api/v1/auth/profile", malloryToken,
                Map.of("username", malloryLower, "email", "not-an-email"));
        assertThat(badEmail.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);

        // Alice still signs in cleanly as herself with her legacy username.
        ResponseEntity<JsonNode> aliceLogin = login(aliceLegacyUsername, "Alice-Pass-1!");
        assertThat(aliceLogin.getStatusCode()).isEqualTo(HttpStatus.OK);
        String aliceToken = aliceLogin.getBody().at("/data/token").asText();
        assertThat(jwtService.parse(aliceToken).getSubject()).isEqualTo(Long.toString(aliceId));

        // Alice may keep her legacy username while updating her email, but cannot rename to another invalid one.
        ResponseEntity<JsonNode> aliceKept = exchange(HttpMethod.PUT, "/api/v1/auth/profile", aliceToken,
                Map.of("username", aliceLegacyUsername, "email", "alice.real." + suffix + "@example.test",
                        "current_password", "Alice-Pass-1!"));
        assertThat(aliceKept.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(aliceKept.getBody().at("/data/username").asText()).isEqualTo(aliceLegacyUsername);

        ResponseEntity<JsonNode> aliceInvalidRename = exchange(HttpMethod.PUT, "/api/v1/auth/profile", aliceToken,
                Map.of("username", "other-" + suffix + "@corp.test", "email", "alice.real." + suffix + "@example.test"));
        assertThat(aliceInvalidRename.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(aliceInvalidRename.getBody().at("/error/code").asText()).isEqualTo("INVALID_USERNAME");
    }

    private long createUser(String username, String email, String password) {
        ResponseEntity<JsonNode> created = exchange(HttpMethod.POST, "/api/v1/platform/users", adminToken(),
                Map.of("username", username, "email", email, "role", "VIEWER", "password", password));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = created.getBody().at("/data/id").asLong();
        createdUsers.add(id);
        return id;
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
