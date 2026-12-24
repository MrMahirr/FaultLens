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
import java.sql.Connection;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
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
 * Shared fixture of the account self-service ITs (P11 / 17): a Mailpit container whose real links
 * are read back, users and workspaces created through the owner connection and removed after each
 * test, cleared Redis auth state, and HTTP helpers. Subclasses share one Spring context.
 */
abstract class AbstractAccountIT extends AbstractIntegrationTest {
    private static final String EXPIRED_DOMAIN = "@expired.test";
    protected static final Pattern EMAIL_CHANGE_LINK =
            Pattern.compile("http://localhost:3000/confirm-email-change#token=([A-Za-z0-9_-]+)");
    protected static final Pattern RESET_LINK =
            Pattern.compile("http://localhost:3000/reset-password#token=([A-Za-z0-9_-]+)");
    protected static final Pattern DELETE_LINK =
            Pattern.compile("http://localhost:3000/confirm-account-deletion#token=([A-Za-z0-9_-]+)");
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
    protected AuthProperties authProperties;

    @Autowired
    protected PasswordEncoder passwordEncoder;

    @Autowired
    protected StringRedisTemplate redis;

    @Autowired
    protected WorkspaceProvisioner workspaceProvisioner;

    @Autowired
    protected GoogleAccountLinker googleAccountLinker;

    @Autowired
    protected ProjectLiveness projectLiveness;

    @Autowired
    protected TransactionTemplate transactionTemplate;

    @MockitoSpyBean
    protected RefreshTokenStore refreshTokenStore;

    protected final JdbcTemplate owner = ownerJdbc();
    protected final List<Long> createdUsers = new ArrayList<>();
    protected final List<Long> createdWorkspaces = new ArrayList<>();

    private boolean originalRegistrationEnabled;
    private boolean originalPasswordResetEnabled;

    @BeforeEach
    void setUp() throws Exception {
        originalRegistrationEnabled = authProperties.isRegistrationEnabled();
        originalPasswordResetEnabled = authProperties.isPasswordResetEnabled();
        authProperties.setRegistrationEnabled(true);
        authProperties.setPasswordResetEnabled(true);
        reset(refreshTokenStore);
        clearRedisAuthState();
        clearMailpit();
    }

    @AfterEach
    void cleanUp() throws Exception {
        authProperties.setRegistrationEnabled(originalRegistrationEnabled);
        authProperties.setPasswordResetEnabled(originalPasswordResetEnabled);
        reset(refreshTokenStore);
        clearRedisAuthState();
        clearMailpit();
        for (Long wsId : createdWorkspaces) {
            owner.update("DELETE FROM api_keys WHERE workspace_id = ?", wsId);
            owner.update("DELETE FROM alarm_rules WHERE workspace_id = ?", wsId);
            owner.update("DELETE FROM log_group_comments WHERE workspace_id = ?", wsId);
            owner.update("DELETE FROM log_group_events WHERE workspace_id = ?", wsId);
            owner.update("DELETE FROM log_groups WHERE workspace_id = ?", wsId);
            owner.update("DELETE FROM workspaces WHERE id = ?", wsId);
        }
        createdWorkspaces.clear();
        for (Long userId : createdUsers) {
            owner.update("DELETE FROM users WHERE id = ?", userId);
        }
        createdUsers.clear();
    }


    /* ── Helpers ────────────────────────────────────────────── */

    /** A request that has to wait for the ones before it, and its answer once they let it go. */
    protected record Waiting(Supplier<ResponseEntity<JsonNode>> request, HttpStatus answer) {
    }

    /**
     * Stops {@code purging}, a request that purges expired registrations, after it has deleted {@code expired}
     * and before it is done (a younger expired registration is held by the test). Starts the other requests one
     * after the other, each once the one before it waits for a lock, then lets go: every one has to succeed.
     */
    protected void whilePurging(long expired, Supplier<ResponseEntity<JsonNode>> purging, HttpStatus purged,
                                List<Waiting> others) throws Exception {
        long held = expiredRegistration(60);
        try (Connection holder = owner.getDataSource().getConnection(); Statement sql = holder.createStatement()) {
            holder.setAutoCommit(false);
            sql.execute("SELECT 1 FROM users WHERE id = " + held + " FOR UPDATE");
            List<Waiting> all = new ArrayList<>(List.of(new Waiting(purging, purged)));
            all.addAll(others);
            List<CompletableFuture<ResponseEntity<JsonNode>>> answers = new ArrayList<>();
            for (Waiting waiting : all) {
                answers.add(CompletableFuture.supplyAsync(waiting.request()));
                awaitWaiting(answers.size(), answers.getLast());
                assertThat(owner.queryForList("SELECT id FROM users WHERE id = ? FOR UPDATE SKIP LOCKED", Long.class, expired))
                        .as("the purge holds the registration").isEmpty();
            }
            holder.rollback();
            for (int i = 0; i < all.size(); i++) {
                ResponseEntity<JsonNode> answer = answers.get(i).get(30, TimeUnit.SECONDS);
                assertThat(answer.getStatusCode()).as("request %d: %s", i, answer.getBody()).isEqualTo(all.get(i).answer());
            }
        }
    }

    /** Until {@code waiting} requests wait for a lock; the latest of them, {@code request}, must not finish. */
    protected void awaitWaiting(int waiting, CompletableFuture<?> request) throws InterruptedException {
        awaitWaitingOrDone(waiting, request);
        assertThat(request).as("the request must wait for a lock").isNotDone();
    }

    protected void awaitWaitingOrDone(int waiting, CompletableFuture<?> request) throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(20);
        while (!request.isDone() && owner.queryForObject("SELECT count(*) FROM pg_stat_activity "
                + "WHERE wait_event_type = 'Lock' AND datname = current_database()", Long.class) < waiting) {
            assertThat(Instant.now()).as("the request never waited").isBefore(deadline);
            Thread.sleep(20);
        }
    }

    /** A never-confirmed registration whose time is over but which the hourly job has not removed yet. */
    protected long expiredRegistration(int ageInHours) {
        String name = "expired-" + shortId();
        long id = owner.queryForObject("INSERT INTO users (username, email, password, role, created_at) "
                + "VALUES (?, ?, 'hash', 'VIEWER', now() - make_interval(hours => ?)) RETURNING id", Long.class, name,
                name + EXPIRED_DOMAIN, ageInHours);
        createdUsers.add(id);
        return id;
    }

    protected ProvisionedWorkspace provisionWorkspace(
            long userId, String username, WorkspaceType type, String workspaceName) {
        ProvisionedWorkspace ws = transactionTemplate.execute(status ->
                workspaceProvisioner.provisionForNewAccount(userId, username, type, workspaceName));
        createdWorkspaces.add(ws.workspaceId());
        return ws;
    }

    protected long createActivatedUser(
            String username, String email, String rawPassword, String locale, Long managedByWsId, boolean verified) {
        String hash = rawPassword == null ? null : passwordEncoder.encode(rawPassword);
        Timestamp now = Timestamp.from(Instant.now());
        long id = owner.queryForObject(
                """
                INSERT INTO users (username, email, password, role, platform_admin, must_change_password,
                                   created_at, activated_at, email_verified_at, locale, managed_by_workspace_id)
                VALUES (?, ?, ?, 'VIEWER', false, false, ?, ?, ?, ?, ?)
                RETURNING id
                """,
                Long.class,
                username, email, hash, now, now, verified ? now : null, locale, managedByWsId);
        createdUsers.add(id);
        return id;
    }

    protected String tokenForUser(long userId) {
        // Issue a fresh JWT via login-equivalent: read username and sign via AuthService/JwtService through refresh?
        // Simpler: use ownerJdbc + JwtService bean directly.
        String username = owner.queryForObject("SELECT username FROM users WHERE id = ?", String.class, userId);
        return jwtService.generateToken(userId, username, List.of("VIEWER"));
    }

    @Autowired
    protected com.faultlens.api.security.JwtService jwtService;

    protected OidcUser fakeOidcUser(String sub, String email, String locale) {
        Instant now = Instant.now();
        Map<String, Object> claims = Map.of(
                "sub", sub,
                "email", email,
                "email_verified", true,
                "locale", locale);
        OidcIdToken idToken = new OidcIdToken("fake-token", now, now.plusSeconds(300), claims);
        return new DefaultOidcUser(List.of(), idToken, new OidcUserInfo(claims));
    }

    protected ResponseEntity<JsonNode> postRefresh(String cookie) {
        HttpHeaders headers = new HttpHeaders();
        if (cookie != null) {
            headers.add(HttpHeaders.COOKIE, cookie);
        }
        return rest.exchange("/api/v1/auth/refresh", HttpMethod.POST, new HttpEntity<>(null, headers), JsonNode.class);
    }

    protected static String extractRefreshCookie(ResponseEntity<?> response) {
        List<String> cookies = response.getHeaders().get(HttpHeaders.SET_COOKIE);
        if (cookies == null) {
            return null;
        }
        for (String header : cookies) {
            if (header.startsWith("faultlens_refresh=")) {
                int semi = header.indexOf(';');
                return semi > 0 ? header.substring(0, semi) : header;
            }
        }
        return null;
    }

    protected static String extractToken(Pattern pattern, String body) {
        Matcher matcher = pattern.matcher(body);
        assertThat(matcher.find()).as("Expected pattern %s in body: %s", pattern, body).isTrue();
        return matcher.group(1);
    }

    protected JsonNode awaitMessageFor(String recipientEmail, String subjectSubstring) throws Exception {
        final JsonNode[] found = new JsonNode[1];
        await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(100)).until(() -> {
            for (JsonNode summary : listMailpitMessages()) {
                boolean matchesRecipient = false;
                for (JsonNode to : summary.at("/To")) {
                    if (recipientEmail.equalsIgnoreCase(to.at("/Address").asText())) {
                        matchesRecipient = true;
                        break;
                    }
                }
                if (matchesRecipient && summary.at("/Subject").asText().contains(subjectSubstring)) {
                    found[0] = fetchMailpitMessage(summary.at("/ID").asText());
                    return true;
                }
            }
            return false;
        });
        return found[0];
    }

    protected List<JsonNode> listMailpitMessages() throws Exception {
        HttpResponse<String> resp = HTTP.send(
                HttpRequest.newBuilder(URI.create(mailpitApiUrl("/api/v1/messages"))).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).isEqualTo(200);
        List<JsonNode> result = new ArrayList<>();
        JSON.readTree(resp.body()).at("/messages").forEach(result::add);
        return result;
    }

    protected JsonNode fetchMailpitMessage(String id) throws Exception {
        HttpResponse<String> resp = HTTP.send(
                HttpRequest.newBuilder(URI.create(mailpitApiUrl("/api/v1/message/" + id))).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).isEqualTo(200);
        return JSON.readTree(resp.body());
    }

    protected void clearMailpit() throws Exception {
        HttpResponse<String> resp = HTTP.send(
                HttpRequest.newBuilder(URI.create(mailpitApiUrl("/api/v1/messages"))).DELETE().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).isBetween(200, 299);
    }

    protected static String mailpitApiUrl(String path) {
        return "http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025) + path;
    }

    protected void clearRedisAuthState() {
        for (String pattern : List.of(
                "faultlens:auth-rate:*",
                "faultlens:auth:*",
                "faultlens:login-fail:*",
                "faultlens:login-lock:*",
                "faultlens:refresh*")) {
            Set<String> keys = redis.keys(pattern);
            if (keys != null && !keys.isEmpty()) {
                redis.delete(keys);
            }
        }
    }

    protected static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
