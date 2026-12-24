package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import com.faultlens.api.account.AuthProperties;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;

/**
 * Verifies that password-verified operations in flight while a password reset completes can never
 * survive the reset (P11 / 23): blocks inside {@link PasswordEncoder#matches} after the old hash
 * was read, completes an admin password reset, releases BCrypt, and asserts the in-flight login,
 * Google link start, or password-confirmed account deletion is refused with {@code 401} (without
 * counting a failed attempt and without creating a session/intent or deleting the account).
 */
class LoginRaceIT extends AbstractIntegrationTest {
    @MockitoSpyBean
    private PasswordEncoder passwordEncoder;

    @Autowired
    private AuthProperties authProperties;

    @Autowired
    private StringRedisTemplate redis;

    private final JdbcTemplate owner = ownerJdbc();
    private final List<Long> createdUsers = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        reset(passwordEncoder);
        clearRaceRedisState();
        for (Long id : createdUsers) {
            owner.update("DELETE FROM users WHERE id = ?", id);
        }
        createdUsers.clear();
    }

    @Test
    void loginInFlightDuringPasswordResetCannotObtainValidSessionAndNormalLoginsStayUnaffected() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String username = "race-" + suffix;
        String oldPassword = "Old-Race-Pass-1!";
        String newPassword = "New-Race-Pass-2!";
        long userId = insertUser(username, "race." + suffix + "@example.test", oldPassword);
        String admin = adminToken();

        CountDownLatch bcryptEntered = new CountDownLatch(1);
        CountDownLatch allowBcryptReturn = new CountDownLatch(1);
        blockPasswordMatch(oldPassword, bcryptEntered, allowBcryptReturn);

        CompletableFuture<ResponseEntity<JsonNode>> inFlight =
                CompletableFuture.supplyAsync(() -> login(username, oldPassword));
        assertThat(bcryptEntered.await(20, TimeUnit.SECONDS)).isTrue();

        // While BCrypt is still running with the old hash, an administrator resets the password
        // (updating users.password and bumping the Redis session epoch).
        ResponseEntity<JsonNode> resetResp = exchange(HttpMethod.POST,
                "/api/v1/platform/users/" + userId + "/reset-password", admin,
                Map.of("password", newPassword));
        assertThat(resetResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        allowBcryptReturn.countDown();
        ResponseEntity<JsonNode> staleLogin = inFlight.get(20, TimeUnit.SECONDS);

        assertThat(staleLogin.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(staleLogin.getBody().at("/error/code").asText()).isEqualTo("AUTH_FAILED");
        assertThat(staleLogin.getHeaders().getOrEmpty(HttpHeaders.SET_COOKIE))
                .noneMatch(c -> c.startsWith("faultlens_refresh="));
        assertThat(redis.opsForValue().get("faultlens:login-failures:id:" + userId)).isNull();

        // Normal logins with the new password and refresh rotation work unaffected.
        reset(passwordEncoder);
        ResponseEntity<JsonNode> normalLogin = login(username, newPassword);
        assertThat(normalLogin.getStatusCode()).isEqualTo(HttpStatus.OK);
        String cookie = normalLogin.getHeaders().get(HttpHeaders.SET_COOKIE).stream()
                .filter(c -> c.startsWith("faultlens_refresh="))
                .map(c -> c.substring(0, c.indexOf(';')))
                .findFirst().orElseThrow();
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.COOKIE, cookie);
        assertThat(rest.exchange("/api/v1/auth/refresh", HttpMethod.POST, new HttpEntity<>(null, headers), JsonNode.class)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void googleLinkStartInFlightDuringPasswordResetReturns401AndCreatesNoIntentOrIdentity() throws Exception {
        String originalClientId = authProperties.getGoogleClientId();
        String originalClientSecret = authProperties.getGoogleClientSecret();
        authProperties.setGoogleClientId("race-google-client-id");
        authProperties.setGoogleClientSecret("race-google-client-secret");
        try {
            clearRaceRedisState();
            String suffix = UUID.randomUUID().toString().substring(0, 8);
            String username = "linkrace-" + suffix;
            String oldPassword = "Old-Link-Race-1!";
            String newPassword = "New-Link-Race-2!";
            long userId = insertUser(username, "linkrace." + suffix + "@example.test", oldPassword);
            String admin = adminToken();
            String userToken = login(username, oldPassword).getBody().at("/data/token").asText();

            CountDownLatch bcryptEntered = new CountDownLatch(1);
            CountDownLatch allowBcryptReturn = new CountDownLatch(1);
            blockPasswordMatch(oldPassword, bcryptEntered, allowBcryptReturn);

            CompletableFuture<ResponseEntity<JsonNode>> inFlight = CompletableFuture.supplyAsync(() -> exchange(
                    HttpMethod.POST, "/api/v1/account/identities/google", userToken,
                    Map.of("password", oldPassword)));
            assertThat(bcryptEntered.await(20, TimeUnit.SECONDS)).isTrue();

            ResponseEntity<JsonNode> resetResp = exchange(HttpMethod.POST,
                    "/api/v1/platform/users/" + userId + "/reset-password", admin,
                    Map.of("password", newPassword));
            assertThat(resetResp.getStatusCode()).isEqualTo(HttpStatus.OK);

            allowBcryptReturn.countDown();
            ResponseEntity<JsonNode> staleLink = inFlight.get(20, TimeUnit.SECONDS);

            assertThat(staleLink.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(staleLink.getBody().at("/error/code").asText()).isEqualTo("INVALID_CREDENTIALS");
            assertThat(staleLink.getHeaders().getOrEmpty(HttpHeaders.SET_COOKIE))
                    .noneMatch(c -> c.startsWith("fl_oauth_link="));
            assertThat(redis.keys("faultlens:oauth-link-intent:*")).isEmpty();
            assertThat(owner.queryForObject("SELECT count(*) FROM user_identities WHERE user_id = ?",
                    Long.class, userId)).isZero();
            assertThat(redis.opsForValue().get("faultlens:login-failures:id:" + userId)).isNull();
        } finally {
            authProperties.setGoogleClientId(originalClientId);
            authProperties.setGoogleClientSecret(originalClientSecret);
        }
    }

    @Test
    void passwordConfirmedDeletionInFlightDuringPasswordResetReturns401AndKeepsAccount() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String username = "delrace-" + suffix;
        String oldPassword = "Old-Del-Race-1!";
        String newPassword = "New-Del-Race-2!";
        long userId = insertUser(username, "delrace." + suffix + "@example.test", oldPassword);
        String admin = adminToken();
        String userToken = login(username, oldPassword).getBody().at("/data/token").asText();

        CountDownLatch bcryptEntered = new CountDownLatch(1);
        CountDownLatch allowBcryptReturn = new CountDownLatch(1);
        blockPasswordMatch(oldPassword, bcryptEntered, allowBcryptReturn);

        CompletableFuture<ResponseEntity<JsonNode>> inFlight = CompletableFuture.supplyAsync(() -> exchange(
                HttpMethod.POST, "/api/v1/account/delete", userToken, Map.of("password", oldPassword)));
        assertThat(bcryptEntered.await(20, TimeUnit.SECONDS)).isTrue();

        ResponseEntity<JsonNode> resetResp = exchange(HttpMethod.POST,
                "/api/v1/platform/users/" + userId + "/reset-password", admin,
                Map.of("password", newPassword));
        assertThat(resetResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        allowBcryptReturn.countDown();
        ResponseEntity<JsonNode> staleDelete = inFlight.get(20, TimeUnit.SECONDS);

        assertThat(staleDelete.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(staleDelete.getBody().at("/error/code").asText()).isEqualTo("INVALID_CREDENTIALS");
        assertThat(owner.queryForObject("SELECT deleted_at IS NULL AND username = ? FROM users WHERE id = ?",
                Boolean.class, username, userId)).isTrue();
        assertThat(redis.opsForValue().get("faultlens:login-failures:id:" + userId)).isNull();

        reset(passwordEncoder);
        assertThat(login(username, newPassword).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private long insertUser(String username, String email, String rawPassword) {
        long userId = owner.queryForObject("""
                INSERT INTO users (username, email, password, role, platform_admin, must_change_password,
                                   created_at, activated_at, email_verified_at)
                VALUES (?, ?, ?, 'VIEWER', false, false, now(), now(), now())
                RETURNING id
                """, Long.class, username, email, passwordEncoder.encode(rawPassword));
        createdUsers.add(userId);
        return userId;
    }

    private void blockPasswordMatch(String password, CountDownLatch entered, CountDownLatch allowReturn) {
        doAnswer(inv -> {
            Object matched = inv.callRealMethod();
            entered.countDown();
            assertThat(allowReturn.await(20, TimeUnit.SECONDS)).isTrue();
            return matched;
        }).when(passwordEncoder).matches(eq(password), anyString());
    }

    private void clearRaceRedisState() {
        for (String pattern : List.of(
                "faultlens:oauth-link-intent:*",
                "faultlens:login-failures:*",
                "faultlens:refresh*")) {
            Set<String> keys = redis.keys(pattern);
            if (keys != null && !keys.isEmpty()) {
                redis.delete(keys);
            }
        }
    }
}
