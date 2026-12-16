package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import tools.jackson.databind.JsonNode;
import com.faultlens.api.security.JwtService;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Locks the security filter chain end to end (P05's Spring Security 7 upgrade rewrites it):
 * JWT login, the forced first-login password change, protected endpoints and the WebSocket
 * handshake (token as {@code bearer} sub-protocol + origin check).
 */
class AuthIT extends AbstractIntegrationTest {
    private static final String ALLOWED_ORIGIN = "http://localhost:3000";

    @Autowired
    private JwtService jwtService;
    private final JdbcTemplate jdbc = ownerJdbc();

    @Test
    void loginWithWrongPasswordIsRejected() {
        ResponseEntity<JsonNode> response = login("admin", "definitely-wrong");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody().at("/success").asBoolean(true)).isFalse();
    }

    @Test
    void protectedEndpointRequiresToken() {
        assertThat(get("/api/v1/alarms", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(get("/api/v1/alarms", "not-a-jwt").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void legacyUsernameSubjectTokenIsUnauthorizedForProtectedEndpoints() {
        String legacy = legacyToken();
        assertThat(get("/api/v1/alarms", legacy).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void authProfileAndPasswordEndpointsRequireCurrentUserIdentity() {
        for (String token : new String[] {null, legacyToken()}) {
            assertThat(get("/api/v1/auth/profile", token).getStatusCode())
                    .as("GET profile with token %s", token == null ? "missing" : "legacy")
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(exchange(HttpMethod.PUT, "/api/v1/auth/profile", token,
                    Map.of("username", "ali", "email", "ali@example.test")).getStatusCode())
                    .as("PUT profile with token %s", token == null ? "missing" : "legacy")
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(exchange(HttpMethod.PUT, "/api/v1/auth/password", token,
                    Map.of("current_password", "old-pass-1", "new_password", "new-pass-2")).getStatusCode())
                    .as("PUT password with token %s", token == null ? "missing" : "legacy")
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
        }
    }

    private static String legacyToken() {
        var signingKey = io.jsonwebtoken.security.Keys.hmacShaKeyFor(
                "faultlens-integration-test-secret-at-least-32-bytes-long"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return io.jsonwebtoken.Jwts.builder()
                .subject("admin")
                .claim("roles", List.of("ADMIN"))
                .issuedAt(new java.util.Date())
                .expiration(new java.util.Date(System.currentTimeMillis() + 60_000))
                .signWith(signingKey, io.jsonwebtoken.Jwts.SIG.HS256)
                .compact();
    }

    @Test
    void validTokenOpensProtectedEndpoints() {
        String token = adminToken();

        assertThat(get("/api/v1/alarms", token).getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<JsonNode> profile = get("/api/v1/auth/profile", token);
        assertThat(profile.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(profile.getBody().at("/data/username").asText()).isEqualTo("admin");
    }

    /** Login as admin and return the refresh cookie value ("faultlens_refresh=..."). */
    private String loginRefreshCookie() {
        adminToken(); // completes the first-login password change if needed
        ResponseEntity<JsonNode> login = login("admin", ADMIN_PASSWORD);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        return refreshCookie(login);
    }

    private static String refreshCookie(ResponseEntity<?> response) {
        String header = response.getHeaders().getFirst(HttpHeaders.SET_COOKIE);
        assertThat(header).contains("faultlens_refresh=").contains("HttpOnly").contains("SameSite=Strict");
        return header.substring(0, header.indexOf(';'));
    }

    private ResponseEntity<JsonNode> postWithCookie(String path, String cookie) {
        HttpHeaders headers = new HttpHeaders();
        if (cookie != null) {
            headers.add(HttpHeaders.COOKIE, cookie);
        }
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(null, headers), JsonNode.class);
    }

    @Test
    void refreshCookieIsSingleUseAndRotates() {
        String cookie = loginRefreshCookie();

        ResponseEntity<JsonNode> refreshed = postWithCookie("/api/v1/auth/refresh", cookie);
        assertThat(refreshed.getStatusCode()).isEqualTo(HttpStatus.OK);
        String token = refreshed.getBody().at("/data/token").asText();
        assertThat(get("/api/v1/alarms", token).getStatusCode()).isEqualTo(HttpStatus.OK);
        String rotated = refreshCookie(refreshed);
        assertThat(rotated).isNotEqualTo(cookie);

        // The old cookie was consumed; the rotated one works once.
        assertThat(postWithCookie("/api/v1/auth/refresh", cookie).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(postWithCookie("/api/v1/auth/refresh", rotated).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(postWithCookie("/api/v1/auth/refresh", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void logoutRevokesTheRefreshCookie() {
        String cookie = loginRefreshCookie();

        ResponseEntity<JsonNode> logout = postWithCookie("/api/v1/auth/logout", cookie);
        assertThat(logout.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        List<String> setCookies = logout.getHeaders().get(HttpHeaders.SET_COOKIE);
        assertThat(setCookies).anyMatch(c -> c.startsWith("faultlens_refresh=") && c.contains("Max-Age=0"));
        assertThat(setCookies).anyMatch(c -> c.startsWith("fl_oauth_link=")
                && c.contains("Path=/api/v1/auth/oauth2")
                && c.contains("Max-Age=0"));
        assertThat(setCookies).anyMatch(c -> c.startsWith("fl_oauth_state=")
                && c.contains("Path=/api/v1/auth/oauth2")
                && c.contains("Max-Age=0"));
        assertThat(postWithCookie("/api/v1/auth/refresh", cookie).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void fiveFailedLoginsLockTheUsernameEvenForTheRightPassword() {
        String username = "lock-" + UUID.randomUUID().toString().substring(0, 8);
        assertThat(exchange(HttpMethod.POST, "/api/v1/platform/users", adminToken(),
                Map.of("username", username, "role", "VIEWER", "password", "initial-pass-1"))
                .getStatusCode()).isEqualTo(HttpStatus.CREATED);

        for (int i = 0; i < 5; i++) {
            assertThat(login(username, "wrong-" + i).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        }
        ResponseEntity<JsonNode> locked = login(username, "initial-pass-1");
        assertThat(locked.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(locked.getBody().at("/error/code").asText()).isEqualTo("LOGIN_LOCKED");
        assertThat(locked.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("900");
    }

    @Test
    void passwordChangeTokenOnlyReachesTheAllowedEndpoints() {
        String restricted = jwtService.generateToken(userId("admin"), "admin", List.of("ADMIN"), true);

        ResponseEntity<JsonNode> blocked = get("/api/v1/alarms", restricted);
        assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(blocked.getBody().at("/error/code").asText()).isEqualTo("PASSWORD_CHANGE_REQUIRED");

        assertThat(get("/api/v1/auth/profile", restricted).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void actuatorHealthIsPublicButMetricsNeedAdmin() {
        assertThat(get("/actuator/health", null).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get("/readyz", null).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get("/livez", null).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get("/actuator/metrics", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(get("/actuator/metrics", adminToken()).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void webSocketAcceptsValidTokenFromAllowedOrigin() throws Exception {
        WebSocketSession session = connect(ALLOWED_ORIGIN, "bearer", adminToken());
        try {
            assertThat(session.isOpen()).isTrue();
            assertThat(session.getAcceptedProtocol()).isEqualTo("bearer");
        } finally {
            session.close();
        }
    }

    @Test
    void webSocketRejectsMissingInvalidOrRestrictedTokens() {
        String restricted = jwtService.generateToken(userId("admin"), "admin", List.of("ADMIN"), true);

        assertThatThrownBy(() -> connect(ALLOWED_ORIGIN)).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> connect(ALLOWED_ORIGIN, "bearer", "not-a-jwt")).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> connect(ALLOWED_ORIGIN, "bearer", restricted)).isInstanceOf(Exception.class);
    }

    @Test
    void renamedUsersOldTokenDoesNotReachTheNewOwnerOfTheName() {
        String sharedName = "rename-" + UUID.randomUUID().toString().substring(0, 8);
        String userA = sharedName;
        String userB = "takeover-" + UUID.randomUUID().toString().substring(0, 8);
        String admin = adminToken();
        assertThat(exchange(HttpMethod.POST, "/api/v1/platform/users", admin,
                Map.of("username", userA, "role", "VIEWER", "password", "first-pass-1"))
                .getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String restrictedA = login(userA, "first-pass-1").getBody().at("/data/token").asText();
        ResponseEntity<JsonNode> changedPassword = exchange(HttpMethod.PUT, "/api/v1/auth/password", restrictedA,
                Map.of("current_password", "first-pass-1", "new_password", "first-pass-2"));
        assertThat(changedPassword.getStatusCode()).isEqualTo(HttpStatus.OK);
        String oldToken = changedPassword.getBody().at("/data/token").asText();
        ResponseEntity<JsonNode> renamed = exchange(HttpMethod.PUT, "/api/v1/auth/profile", oldToken,
                Map.of("username", userB, "email", "a@example.test", "current_password", "first-pass-2"));
        assertThat(renamed.getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(exchange(HttpMethod.POST, "/api/v1/platform/users", admin,
                Map.of("username", userA, "role", "VIEWER", "password", "second-pass-1"))
                .getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<JsonNode> oldTokenProfile = get("/api/v1/auth/profile", oldToken);
        assertThat(oldTokenProfile.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(oldTokenProfile.getBody().at("/data/username").asText()).isEqualTo(userB);

        ResponseEntity<JsonNode> oldTokenUpdate = exchange(HttpMethod.PUT, "/api/v1/auth/profile", oldToken,
                Map.of("username", userB, "email", "changed@example.test", "current_password", "first-pass-2"));
        assertThat(oldTokenUpdate.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get("/api/v1/auth/profile", oldToken).getBody().at("/data/email_pending").asText())
                .isEqualTo("changed@example.test");
        String ownerToken = login(userA, "second-pass-1").getBody().at("/data/token").asText();
        ResponseEntity<JsonNode> newOwnerProfile = get("/api/v1/auth/profile", ownerToken);
        assertThat(newOwnerProfile.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(newOwnerProfile.getBody().at("/data/username").asText()).isEqualTo(userA);
        assertThat(newOwnerProfile.getBody().at("/data/email").asText()).isNullOrEmpty();
        assertThat(newOwnerProfile.getBody().at("/data/email_pending").asText()).isNullOrEmpty();
    }

    private long userId(String username) {
        return jdbc.queryForObject("SELECT id FROM users WHERE username = ?", Long.class, username);
    }

    @Test
    void webSocketRejectsForeignOrigin() {
        assertThatThrownBy(() -> connect("http://evil.example", "bearer", adminToken())).isInstanceOf(Exception.class);
    }

    private WebSocketSession connect(String origin, String... protocols) throws Exception {
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.setOrigin(origin);
        if (protocols.length > 0) {
            headers.setSecWebSocketProtocol(List.of(protocols));
        }
        return new StandardWebSocketClient()
                .execute(new TextWebSocketHandler(), headers, URI.create("ws://localhost:" + port + "/ws/logs?project=" + DEFAULT_PROJECT))
                .get(10, TimeUnit.SECONDS);
    }
}
