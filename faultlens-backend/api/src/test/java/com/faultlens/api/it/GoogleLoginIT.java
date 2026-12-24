package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import com.faultlens.api.account.AuthProperties;
import com.faultlens.api.oauth.GoogleAccountLinker;
import com.faultlens.api.oauth.LinkResult;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.jsonwebtoken.Jwts;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.NestedTestConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * End-to-end Google OIDC + PKCE sign-in, state replay defence, cookie-bound account linking/unlinking,
 * negative OIDC token validation, encoded-path rate limiting, and disabled-mode integration tests
 * against an in-process fake OIDC provider (P11 / 15).
 */
class GoogleLoginIT {
    private static final String APP_URL = "http://localhost:3000";
    private static final String API_PUBLIC_URL = "https://api.test.faultlens.example";
    private static final String CLIENT_ID = "test-google-client-id";
    private static final String CLIENT_SECRET = "test-google-client-secret";
    private static final ObjectMapper JSON = JsonMapper.builder().build();
    private static final HttpClient NO_REDIRECT_HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    @Nested
    @NestedTestConfiguration(NestedTestConfiguration.EnclosingConfiguration.OVERRIDE)
    class Disabled extends AbstractIntegrationTest {
        @Test
        void appStartsWithGoogleDisabledAndOAuthEndpointsReturn404() throws Exception {
            ResponseEntity<JsonNode> config = get("/api/v1/auth/config", null);
            assertThat(config.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(config.getBody().at("/data/google_enabled").asBoolean()).isFalse();

            HttpResponse<String> authorize = NO_REDIRECT_HTTP.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/oauth2/authorize/google"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(authorize.statusCode()).isEqualTo(404);

            ResponseEntity<JsonNode> linkResp = exchange(
                    HttpMethod.POST, "/api/v1/account/identities/google", adminToken(), Map.of("password", ADMIN_PASSWORD));
            assertThat(linkResp.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(linkResp.getBody().at("/error/code").asText()).isEqualTo("GOOGLE_DISABLED");
        }
    }

    @Nested
    @NestedTestConfiguration(NestedTestConfiguration.EnclosingConfiguration.OVERRIDE)
    class Enabled extends AbstractIntegrationTest {
        private static FakeOidcProvider oidc;

        static {
            try {
                oidc = new FakeOidcProvider();
                oidc.start();
            } catch (Exception ex) {
                throw new ExceptionInInitializerError(ex);
            }
        }

        @DynamicPropertySource
        static void googleProperties(DynamicPropertyRegistry registry) {
            registry.add("faultlens.auth.google-client-id", () -> CLIENT_ID);
            registry.add("faultlens.auth.google-client-secret", () -> CLIENT_SECRET);
            registry.add("faultlens.auth.api-public-url", () -> API_PUBLIC_URL);
            registry.add("faultlens.auth.google-issuer-uri", () -> oidc.issuerUri());
            registry.add("faultlens.notifications.app-url", () -> APP_URL);
        }

        @Autowired
        private AuthProperties authProperties;

        @Autowired
        private PasswordEncoder passwordEncoder;

        @Autowired
        private StringRedisTemplate redis;

        @MockitoSpyBean
        private GoogleAccountLinker googleAccountLinker;

        private final JdbcTemplate owner = ownerJdbc();
        private final List<Long> createdUsers = new ArrayList<>();
        private final List<Long> createdWorkspaces = new ArrayList<>();

        private boolean originalRegistrationEnabled;
        private long originalOAuthRateLimit;

        @BeforeAll
        static void ensureOidcRunning() {
            assertThat(oidc.issuerUri()).startsWith("http://127.0.0.1:");
        }

        @AfterAll
        static void stopOidc() {
            if (oidc != null) {
                oidc.stop();
            }
        }

        @BeforeEach
        void setUp() {
            originalRegistrationEnabled = authProperties.isRegistrationEnabled();
            originalOAuthRateLimit = authProperties.getOauthAuthorizeRateLimitPerHourPerIp();
            authProperties.setRegistrationEnabled(true);
            authProperties.setOauthAuthorizeRateLimitPerHourPerIp(30);
            reset(googleAccountLinker);
            oidc.reset();
            clearOAuthRedisState();
        }

        @AfterEach
        void cleanUp() {
            reset(googleAccountLinker);
            oidc.reset();
            authProperties.setRegistrationEnabled(originalRegistrationEnabled);
            authProperties.setOauthAuthorizeRateLimitPerHourPerIp(originalOAuthRateLimit);
            clearOAuthRedisState();
            createdWorkspaces.forEach(id -> owner.update("DELETE FROM workspaces WHERE id = ?", id));
            createdWorkspaces.clear();
            createdUsers.forEach(id -> owner.update("DELETE FROM users WHERE id = ?", id));
            createdUsers.clear();
        }

        @Test
        void fullHappyPathCreatesAccountSetsRefreshCookieEnforcesPkceAndRefreshWorks() throws Exception {
            ResponseEntity<JsonNode> config = get("/api/v1/auth/config", null);
            assertThat(config.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(config.getBody().at("/data/google_enabled").asBoolean()).isTrue();

            String suffix = shortId();
            String sub = "google-sub-" + suffix;
            String email = "alice." + suffix + "@gmail.com";
            oidc.setNextUser(new FakeUser(sub, email, Boolean.TRUE, null, "tr"));

            // Step 1: start authorize flow
            AuthorizeResult auth = startAuthorize("/api/v1/auth/oauth2/authorize/google");
            assertThat(auth.status()).isEqualTo(302);
            assertThat(auth.noJsessionId()).isTrue();
            assertThat(auth.stateCookie()).contains("fl_oauth_state=");
            assertThat(auth.stateCookie()).contains("HttpOnly");
            assertThat(auth.stateCookie()).contains("SameSite=Lax");
            assertThat(auth.stateCookie()).contains("Path=/api/v1/auth/oauth2");

            // Redirect URI comes from API_PUBLIC_URL config, never from request host/port.
            assertThat(auth.authorizeParams().get("redirect_uri"))
                    .isEqualTo(API_PUBLIC_URL + "/api/v1/auth/oauth2/callback/google");
            // PKCE S256 parameters must be sent to authorize endpoint (and no prompt=consent on plain sign-in).
            assertThat(auth.authorizeParams().get("code_challenge_method")).isEqualTo("S256");
            assertThat(auth.authorizeParams().get("code_challenge")).isNotBlank();
            assertThat(auth.authorizeParams().get("nonce")).isNotBlank();
            assertThat(auth.authorizeParams().get("state")).isNotBlank();
            assertThat(auth.authorizeParams()).doesNotContainKey("prompt");

            String code = oidc.issueCodeFor(
                    auth.authorizeParams().get("state"),
                    auth.authorizeParams().get("nonce"),
                    auth.authorizeParams().get("code_challenge"),
                    auth.authorizeParams().get("redirect_uri"));

            // Step 2: callback exchanges code (and validates PKCE code_verifier) -> 302 to APP_URL/auth/callback?new=1
            HttpResponse<String> callback = sendCallback(code, auth.authorizeParams().get("state"), auth.stateCookieValue());
            assertThat(callback.statusCode()).isEqualTo(302);
            String location = callback.headers().firstValue("Location").orElse("");
            assertThat(location).isEqualTo(APP_URL + "/auth/callback?new=1");
            assertThat(location).doesNotContain("token").doesNotContain("code=").doesNotContain("state=");

            // Fake OIDC provider verified that code_verifier was sent and matched code_challenge via S256!
            assertThat(oidc.lastVerifiedCodeVerifier()).isNotBlank();

            List<String> cookies = callback.headers().allValues("Set-Cookie");
            assertThat(cookies).noneMatch(c -> c.startsWith("JSESSIONID="));
            String refreshCookie = cookies.stream()
                    .filter(c -> c.startsWith("faultlens_refresh="))
                    .findFirst().orElse(null);
            assertThat(refreshCookie).isNotNull();
            assertThat(refreshCookie).contains("HttpOnly").contains("SameSite=Strict").contains("Path=/api/v1/auth");
            // fl_oauth_state cookie must be cleared afterwards
            assertThat(cookies).anyMatch(c -> c.startsWith("fl_oauth_state=") && c.contains("Max-Age=0"));

            // Step 3: POST /api/v1/auth/refresh with the refresh cookie issues a valid access JWT
            String refreshTokenValue = extractCookieValue(refreshCookie);
            HttpResponse<String> refreshed = NO_REDIRECT_HTTP.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/refresh"))
                            .header("Cookie", "faultlens_refresh=" + refreshTokenValue)
                            .POST(HttpRequest.BodyPublishers.noBody())
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(refreshed.statusCode()).isEqualTo(200);
            JsonNode refreshJson = JSON.readTree(refreshed.body());
            String accessToken = refreshJson.at("/data/token").asText();
            assertThat(accessToken).isNotBlank();

            // Record created user & workspace for cleanup
            Long userId = owner.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
            assertThat(userId).isNotNull();
            createdUsers.add(userId);
            List<Long> wsIds = owner.queryForList(
                    "SELECT workspace_id FROM workspace_members WHERE user_id = ?", Long.class, userId);
            createdWorkspaces.addAll(wsIds);
            assertThat(wsIds).hasSize(1);

            // Step 4: Unlink without a password must return 409 PASSWORD_REQUIRED
            ResponseEntity<JsonNode> unlinkNoPwd = exchange(
                    HttpMethod.DELETE, "/api/v1/account/identities/google", accessToken, null);
            assertThat(unlinkNoPwd.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(unlinkNoPwd.getBody().at("/error/code").asText()).isEqualTo("PASSWORD_REQUIRED");

            // Step 5: Second sign-in redirects without ?new=1
            AuthorizeResult auth2 = startAuthorize("/api/v1/auth/oauth2/authorize/google");
            String code2 = oidc.issueCodeFor(
                    auth2.authorizeParams().get("state"),
                    auth2.authorizeParams().get("nonce"),
                    auth2.authorizeParams().get("code_challenge"),
                    auth2.authorizeParams().get("redirect_uri"));
            HttpResponse<String> callback2 = sendCallback(code2, auth2.authorizeParams().get("state"), auth2.stateCookieValue());
            assertThat(callback2.statusCode()).isEqualTo(302);
            assertThat(callback2.headers().firstValue("Location").orElse("")).isEqualTo(APP_URL + "/auth/callback");
        }

        @Test
        void emailVerifiedAsStringTrueIsAccepted() throws Exception {
            String suffix = shortId();
            String email = "stringbool." + suffix + "@gmail.com";
            oidc.setNextUser(new FakeUser("sub-strbool-" + suffix, email, "true", null, "en"));

            AuthorizeResult auth = startAuthorize("/api/v1/auth/oauth2/authorize/google");
            String code = oidc.issueCodeFor(
                    auth.authorizeParams().get("state"),
                    auth.authorizeParams().get("nonce"),
                    auth.authorizeParams().get("code_challenge"),
                    auth.authorizeParams().get("redirect_uri"));

            HttpResponse<String> callback = sendCallback(code, auth.authorizeParams().get("state"), auth.stateCookieValue());
            assertThat(callback.statusCode()).isEqualTo(302);
            assertThat(callback.headers().firstValue("Location").orElse(""))
                    .isEqualTo(APP_URL + "/auth/callback?new=1");
            assertThat(callback.headers().allValues("Set-Cookie"))
                    .anyMatch(c -> c.startsWith("faultlens_refresh="));

            Long userId = owner.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
            assertThat(userId).isNotNull();
            createdUsers.add(userId);
            createdWorkspaces.addAll(owner.queryForList(
                    "SELECT workspace_id FROM workspace_members WHERE user_id = ?", Long.class, userId));
        }

        @Test
        void wrongStateIsRejectedWithoutRefreshCookie() throws Exception {
            AuthorizeResult auth = startAuthorize("/api/v1/auth/oauth2/authorize/google");
            String code = oidc.issueCodeFor(
                    auth.authorizeParams().get("state"),
                    auth.authorizeParams().get("nonce"),
                    auth.authorizeParams().get("code_challenge"),
                    auth.authorizeParams().get("redirect_uri"));

            HttpResponse<String> callback = sendCallback(code, "wrong-state-value", auth.stateCookieValue());
            assertThat(callback.statusCode()).isEqualTo(302);
            assertThat(callback.headers().firstValue("Location").orElse(""))
                    .isEqualTo(APP_URL + "/auth/callback?error=OAUTH_FAILED");
            assertThat(callback.headers().allValues("Set-Cookie"))
                    .noneMatch(c -> c.startsWith("faultlens_refresh="));
        }

        @Test
        void sameStateCannotBeUsedTwice() throws Exception {
            // M2: prove single-use at the authz-request store (GETDEL) by issuing a FRESH code
            // for the same state/nonce/challenge, asserting the Redis key is gone after the first
            // callback, and asserting the fake token endpoint is NOT called on replay.
            String suffix = shortId();
            String email = "replay." + suffix + "@gmail.com";
            oidc.setNextUser(new FakeUser("sub-replay-" + suffix, email, Boolean.TRUE, null, "en"));

            AuthorizeResult auth = startAuthorize("/api/v1/auth/oauth2/authorize/google");
            String state = auth.authorizeParams().get("state");
            String nonce = auth.authorizeParams().get("nonce");
            String challenge = auth.authorizeParams().get("code_challenge");
            String redirectUri = auth.authorizeParams().get("redirect_uri");

            Set<String> keysBefore = redis.keys("faultlens:oauth-authz-req:*");
            assertThat(keysBefore).hasSize(1);

            String firstCode = oidc.issueCodeFor(state, nonce, challenge, redirectUri);
            HttpResponse<String> first = sendCallback(firstCode, state, auth.stateCookieValue());
            assertThat(first.statusCode()).isEqualTo(302);
            assertThat(first.headers().firstValue("Location").orElse("")).isEqualTo(APP_URL + "/auth/callback?new=1");
            assertThat(oidc.tokenEndpointCalls()).isEqualTo(1);
            assertThat(redis.keys("faultlens:oauth-authz-req:*")).isEmpty();

            Long userId = owner.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
            createdUsers.add(userId);
            createdWorkspaces.addAll(owner.queryForList(
                    "SELECT workspace_id FROM workspace_members WHERE user_id = ?", Long.class, userId));

            // Issue a brand-new authorization code for the exact same state/nonce/challenge and replay
            String freshReplayCode = oidc.issueCodeFor(state, nonce, challenge, redirectUri);
            HttpResponse<String> replay = sendCallback(freshReplayCode, state, auth.stateCookieValue());
            assertThat(replay.statusCode()).isEqualTo(302);
            assertThat(replay.headers().firstValue("Location").orElse(""))
                    .isEqualTo(APP_URL + "/auth/callback?error=OAUTH_FAILED");
            assertThat(replay.headers().allValues("Set-Cookie"))
                    .noneMatch(c -> c.startsWith("faultlens_refresh="));
            assertThat(oidc.tokenEndpointCalls()).isEqualTo(1);
        }

        @Test
        void nonceMismatchIsRejectedWithoutRefreshCookie() throws Exception {
            oidc.setNextUser(new FakeUser("sub-nonce-" + shortId(), "nonce." + shortId() + "@gmail.com", Boolean.TRUE, null, "en"));
            oidc.setTokenOverrides(new TokenOverrides("wrong-nonce-claim", null, null, false));

            AuthorizeResult auth = startAuthorize("/api/v1/auth/oauth2/authorize/google");
            String code = oidc.issueCodeFor(
                    auth.authorizeParams().get("state"),
                    auth.authorizeParams().get("nonce"),
                    auth.authorizeParams().get("code_challenge"),
                    auth.authorizeParams().get("redirect_uri"));

            HttpResponse<String> cb = sendCallback(code, auth.authorizeParams().get("state"), auth.stateCookieValue());
            assertThat(cb.statusCode()).isEqualTo(302);
            assertThat(cb.headers().firstValue("Location").orElse(""))
                    .isEqualTo(APP_URL + "/auth/callback?error=OAUTH_FAILED");
            assertThat(cb.headers().allValues("Set-Cookie"))
                    .noneMatch(c -> c.startsWith("faultlens_refresh="));
        }

        @Test
        void wrongAudienceIsRejectedWithoutRefreshCookie() throws Exception {
            oidc.setNextUser(new FakeUser("sub-aud-" + shortId(), "aud." + shortId() + "@gmail.com", Boolean.TRUE, null, "en"));
            oidc.setTokenOverrides(new TokenOverrides(null, "some-other-client-id", null, false));

            AuthorizeResult auth = startAuthorize("/api/v1/auth/oauth2/authorize/google");
            String code = oidc.issueCodeFor(
                    auth.authorizeParams().get("state"),
                    auth.authorizeParams().get("nonce"),
                    auth.authorizeParams().get("code_challenge"),
                    auth.authorizeParams().get("redirect_uri"));

            HttpResponse<String> cb = sendCallback(code, auth.authorizeParams().get("state"), auth.stateCookieValue());
            assertThat(cb.statusCode()).isEqualTo(302);
            assertThat(cb.headers().firstValue("Location").orElse(""))
                    .isEqualTo(APP_URL + "/auth/callback?error=OAUTH_FAILED");
            assertThat(cb.headers().allValues("Set-Cookie"))
                    .noneMatch(c -> c.startsWith("faultlens_refresh="));
        }

        @Test
        void wrongIssuerIsRejectedWithoutRefreshCookie() throws Exception {
            oidc.setNextUser(new FakeUser("sub-iss-" + shortId(), "iss." + shortId() + "@gmail.com", Boolean.TRUE, null, "en"));
            oidc.setTokenOverrides(new TokenOverrides(null, null, "https://evil.issuer.example", false));

            AuthorizeResult auth = startAuthorize("/api/v1/auth/oauth2/authorize/google");
            String code = oidc.issueCodeFor(
                    auth.authorizeParams().get("state"),
                    auth.authorizeParams().get("nonce"),
                    auth.authorizeParams().get("code_challenge"),
                    auth.authorizeParams().get("redirect_uri"));

            HttpResponse<String> cb = sendCallback(code, auth.authorizeParams().get("state"), auth.stateCookieValue());
            assertThat(cb.statusCode()).isEqualTo(302);
            assertThat(cb.headers().firstValue("Location").orElse(""))
                    .isEqualTo(APP_URL + "/auth/callback?error=OAUTH_FAILED");
            assertThat(cb.headers().allValues("Set-Cookie"))
                    .noneMatch(c -> c.startsWith("faultlens_refresh="));
        }

        @Test
        void badSignatureIsRejectedWithoutRefreshCookie() throws Exception {
            oidc.setNextUser(new FakeUser("sub-sig-" + shortId(), "sig." + shortId() + "@gmail.com", Boolean.TRUE, null, "en"));
            oidc.setTokenOverrides(new TokenOverrides(null, null, null, true));

            AuthorizeResult auth = startAuthorize("/api/v1/auth/oauth2/authorize/google");
            String code = oidc.issueCodeFor(
                    auth.authorizeParams().get("state"),
                    auth.authorizeParams().get("nonce"),
                    auth.authorizeParams().get("code_challenge"),
                    auth.authorizeParams().get("redirect_uri"));

            HttpResponse<String> cb = sendCallback(code, auth.authorizeParams().get("state"), auth.stateCookieValue());
            assertThat(cb.statusCode()).isEqualTo(302);
            assertThat(cb.headers().firstValue("Location").orElse(""))
                    .isEqualTo(APP_URL + "/auth/callback?error=OAUTH_FAILED");
            assertThat(cb.headers().allValues("Set-Cookie"))
                    .noneMatch(c -> c.startsWith("faultlens_refresh="));
        }

        @Test
        void userCancellationRedirectsWithOAuthCancelled() throws Exception {
            AuthorizeResult auth = startAuthorize("/api/v1/auth/oauth2/authorize/google");
            HttpResponse<String> callback = NO_REDIRECT_HTTP.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port
                                    + "/api/v1/auth/oauth2/callback/google?error=access_denied&state="
                                    + auth.authorizeParams().get("state")))
                            .header("Cookie", "fl_oauth_state=" + auth.stateCookieValue())
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());

            assertThat(callback.statusCode()).isEqualTo(302);
            assertThat(callback.headers().firstValue("Location").orElse(""))
                    .isEqualTo(APP_URL + "/auth/callback?error=OAUTH_CANCELLED");
            assertThat(callback.headers().allValues("Set-Cookie"))
                    .noneMatch(c -> c.startsWith("faultlens_refresh="));
        }

        @Test
        void linkFlowRequiresCookieFromInitiatingBrowserAndNeverPutsIntentInUrl() throws Exception {
            // H1: User A creates a link intent; opening authorize_url without A's fl_oauth_link cookie
            // (e.g. victim browser in login-CSRF attack) fails with OAUTH_FAILED and starts no flow.
            String suffix = shortId();
            String username = "csrfuser-" + suffix;
            String password = "Csrf-Password-1!";
            long userAId = createActivatedUser(username, "csrf." + suffix + "@example.org", password, null);
            String tokenA = login(username, password).getBody().at("/data/token").asText();

            ResponseEntity<JsonNode> start = exchange(
                    HttpMethod.POST, "/api/v1/account/identities/google", tokenA, Map.of("password", password));
            assertThat(start.getStatusCode()).isEqualTo(HttpStatus.OK);
            String authorizeUrl = start.getBody().at("/data/authorize_url").asText();
            assertThat(authorizeUrl).isEqualTo(API_PUBLIC_URL + "/api/v1/auth/oauth2/authorize/google?mode=link");

            String linkCookieHeader = findSetCookie(start.getHeaders().get(HttpHeaders.SET_COOKIE), "fl_oauth_link=");
            assertThat(linkCookieHeader)
                    .contains("HttpOnly")
                    .contains("SameSite=Lax")
                    .contains("Path=/api/v1/auth/oauth2")
                    .contains("Max-Age=120");
            String intentValue = extractCookieValue(linkCookieHeader);
            assertThat(intentValue).isNotBlank();
            assertThat(authorizeUrl).doesNotContain(intentValue);

            URI parsed = URI.create(authorizeUrl);
            String pathWithQuery = parsed.getRawPath() + "?" + parsed.getRawQuery();

            // Victim browser opens authorize_url WITHOUT User A's cookie -> OAUTH_FAILED, no flow started
            HttpResponse<String> withoutCookie = NO_REDIRECT_HTTP.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + pathWithQuery)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(withoutCookie.statusCode()).isEqualTo(302);
            assertThat(withoutCookie.headers().firstValue("Location").orElse(""))
                    .isEqualTo(APP_URL + "/auth/callback?error=OAUTH_FAILED");
            assertThat(withoutCookie.headers().allValues("Set-Cookie"))
                    .noneMatch(c -> c.startsWith("fl_oauth_state="));
            assertThat(redis.keys("faultlens:oauth-authz-req:*")).isEmpty();
            Integer linkedCount = owner.queryForObject(
                    "SELECT count(*) FROM user_identities WHERE user_id = ?", Integer.class, userAId);
            assertThat(linkedCount).isZero();

            // User A's own browser WITH the fl_oauth_link cookie succeeds; intent never appears in any URL
            String googleSub = "sub-csrf-ok-" + suffix;
            String googleEmail = "csrfok." + suffix + "@gmail.com";
            oidc.setNextUser(new FakeUser(googleSub, googleEmail, Boolean.TRUE, null, "en"));

            AuthorizeResult auth = startAuthorizeWithLinkCookie(pathWithQuery, intentValue);
            assertThat(auth.status()).isEqualTo(302);
            assertThat(auth.location()).doesNotContain(intentValue);
            assertThat(auth.authorizeParams().get("prompt")).isEqualTo("select_account consent");
            assertThat(auth.allSetCookies())
                    .anyMatch(c -> c.startsWith("fl_oauth_link=") && c.contains("Max-Age=0"));

            String code = oidc.issueCodeFor(
                    auth.authorizeParams().get("state"),
                    auth.authorizeParams().get("nonce"),
                    auth.authorizeParams().get("code_challenge"),
                    auth.authorizeParams().get("redirect_uri"));
            HttpResponse<String> callback = sendCallback(code, auth.authorizeParams().get("state"), auth.stateCookieValue());
            assertThat(callback.statusCode()).isEqualTo(302);
            String callbackLocation = callback.headers().firstValue("Location").orElse("");
            assertThat(callbackLocation).isEqualTo(APP_URL + "/account?linked=google");
            assertThat(callbackLocation).doesNotContain(intentValue);

            Integer linkedAfter = owner.queryForObject(
                    "SELECT count(*) FROM user_identities WHERE user_id = ? AND subject = ?",
                    Integer.class, userAId, googleSub);
            assertThat(linkedAfter).isEqualTo(1);
        }

        @Test
        void plainSignInIgnoresStrayLinkCookie() throws Exception {
            String suffix = shortId();
            String username = "stray-" + suffix;
            String password = "Stray-Password-1!";
            long userAId = createActivatedUser(username, "stray." + suffix + "@example.org", password, null);
            String tokenA = login(username, password).getBody().at("/data/token").asText();

            ResponseEntity<JsonNode> start = exchange(
                    HttpMethod.POST, "/api/v1/account/identities/google", tokenA, Map.of("password", password));
            assertThat(start.getStatusCode()).isEqualTo(HttpStatus.OK);
            String intentValue = extractCookieValue(
                    findSetCookie(start.getHeaders().get(HttpHeaders.SET_COOKIE), "fl_oauth_link="));

            // Plain sign-in (NO ?mode=link) carrying the stray fl_oauth_link cookie must NOT link to user A
            String googleEmail = "plain." + suffix + "@gmail.com";
            oidc.setNextUser(new FakeUser("sub-plain-" + suffix, googleEmail, Boolean.TRUE, null, "en"));

            AuthorizeResult auth = startAuthorizeWithLinkCookie("/api/v1/auth/oauth2/authorize/google", intentValue);
            assertThat(auth.status()).isEqualTo(302);
            assertThat(auth.authorizeParams()).doesNotContainKey("prompt");

            String code = oidc.issueCodeFor(
                    auth.authorizeParams().get("state"),
                    auth.authorizeParams().get("nonce"),
                    auth.authorizeParams().get("code_challenge"),
                    auth.authorizeParams().get("redirect_uri"));
            HttpResponse<String> callback = sendCallback(code, auth.authorizeParams().get("state"), auth.stateCookieValue());
            assertThat(callback.statusCode()).isEqualTo(302);
            assertThat(callback.headers().firstValue("Location").orElse(""))
                    .isEqualTo(APP_URL + "/auth/callback?new=1");
            assertThat(callback.headers().allValues("Set-Cookie"))
                    .anyMatch(c -> c.startsWith("faultlens_refresh="));

            Integer userALinked = owner.queryForObject(
                    "SELECT count(*) FROM user_identities WHERE user_id = ?", Integer.class, userAId);
            assertThat(userALinked).isZero();

            Long newUserId = owner.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, googleEmail);
            assertThat(newUserId).isNotNull().isNotEqualTo(userAId);
            createdUsers.add(newUserId);
            createdWorkspaces.addAll(owner.queryForList(
                    "SELECT workspace_id FROM workspace_members WHERE user_id = ?", Long.class, newUserId));
        }

        @Test
        void accountLinkAndUnlinkFlowWorksAndEnforcesPasswordAndOwnership() throws Exception {
            String suffix = shortId();
            String username = "linkuser-" + suffix;
            String email = "linkuser." + suffix + "@example.org";
            String password = "Link-Password-1!";
            long userId = createActivatedUser(username, email, password, null);
            String token = login(username, password).getBody().at("/data/token").asText();

            // Initially no linked identities, has_password = true
            ResponseEntity<JsonNode> initial = get("/api/v1/account/identities", token);
            assertThat(initial.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(initial.getBody().at("/data/identities")).isEmpty();
            assertThat(initial.getBody().at("/data/has_password").asBoolean()).isTrue();

            // Wrong password -> 401 INVALID_CREDENTIALS
            ResponseEntity<JsonNode> badPwd = exchange(
                    HttpMethod.POST, "/api/v1/account/identities/google", token, Map.of("password", "Wrong-Pass-9!"));
            assertThat(badPwd.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(badPwd.getBody().at("/error/code").asText()).isEqualTo("INVALID_CREDENTIALS");

            // Valid password -> plain ?mode=link authorize_url + fl_oauth_link cookie
            ResponseEntity<JsonNode> startLink = exchange(
                    HttpMethod.POST, "/api/v1/account/identities/google", token, Map.of("password", password));
            assertThat(startLink.getStatusCode()).isEqualTo(HttpStatus.OK);
            String authorizeUrl = startLink.getBody().at("/data/authorize_url").asText();
            assertThat(authorizeUrl).isEqualTo(API_PUBLIC_URL + "/api/v1/auth/oauth2/authorize/google?mode=link");
            String linkCookieVal = extractCookieValue(
                    findSetCookie(startLink.getHeaders().get(HttpHeaders.SET_COOKIE), "fl_oauth_link="));

            // Follow authorize -> callback with a Google account (even with a different email!)
            String googleSub = "sub-linked-" + suffix;
            String googleEmail = "linked." + suffix + "@gmail.com";
            oidc.setNextUser(new FakeUser(googleSub, googleEmail, Boolean.TRUE, null, "en"));

            URI parsed = URI.create(authorizeUrl);
            String pathWithQuery = parsed.getRawPath() + "?" + parsed.getRawQuery();
            AuthorizeResult auth = startAuthorizeWithLinkCookie(pathWithQuery, linkCookieVal);
            assertThat(auth.status()).isEqualTo(302);
            assertThat(auth.authorizeParams().get("prompt")).isEqualTo("select_account consent");

            String code = oidc.issueCodeFor(
                    auth.authorizeParams().get("state"),
                    auth.authorizeParams().get("nonce"),
                    auth.authorizeParams().get("code_challenge"),
                    auth.authorizeParams().get("redirect_uri"));
            HttpResponse<String> callback = sendCallback(code, auth.authorizeParams().get("state"), auth.stateCookieValue());

            assertThat(callback.statusCode()).isEqualTo(302);
            assertThat(callback.headers().firstValue("Location").orElse(""))
                    .isEqualTo(APP_URL + "/account?linked=google");
            // Link flow must NOT issue a refresh cookie!
            assertThat(callback.headers().allValues("Set-Cookie"))
                    .noneMatch(c -> c.startsWith("faultlens_refresh="));

            // GET /account/identities now returns the linked Google identity
            ResponseEntity<JsonNode> afterLink = get("/api/v1/account/identities", token);
            assertThat(afterLink.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(afterLink.getBody().at("/data/identities")).hasSize(1);
            assertThat(afterLink.getBody().at("/data/identities/0/provider").asText()).isEqualTo("google");
            assertThat(afterLink.getBody().at("/data/identities/0/email").asText()).isEqualTo(googleEmail);
            assertThat(afterLink.getBody().at("/data/identities/0/created_at").asText()).isNotBlank();

            // Trying to link again -> 409 IDENTITY_ALREADY_LINKED
            ResponseEntity<JsonNode> alreadyLinked = exchange(
                    HttpMethod.POST, "/api/v1/account/identities/google", token, Map.of("password", password));
            assertThat(alreadyLinked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(alreadyLinked.getBody().at("/error/code").asText()).isEqualTo("IDENTITY_ALREADY_LINKED");

            // Another user trying to link the SAME Google sub -> error=IDENTITY_IN_USE
            String otherUser = "other-" + suffix;
            long otherId = createActivatedUser(otherUser, "other." + suffix + "@example.org", password, null);
            String otherToken = login(otherUser, password).getBody().at("/data/token").asText();
            ResponseEntity<JsonNode> otherStart = exchange(
                    HttpMethod.POST, "/api/v1/account/identities/google", otherToken, Map.of("password", password));
            assertThat(otherStart.getStatusCode()).isEqualTo(HttpStatus.OK);
            URI otherUri = URI.create(otherStart.getBody().at("/data/authorize_url").asText());
            String otherLinkCookie = extractCookieValue(
                    findSetCookie(otherStart.getHeaders().get(HttpHeaders.SET_COOKIE), "fl_oauth_link="));
            AuthorizeResult otherAuth = startAuthorizeWithLinkCookie(
                    otherUri.getRawPath() + "?" + otherUri.getRawQuery(), otherLinkCookie);
            String otherCode = oidc.issueCodeFor(
                    otherAuth.authorizeParams().get("state"),
                    otherAuth.authorizeParams().get("nonce"),
                    otherAuth.authorizeParams().get("code_challenge"),
                    otherAuth.authorizeParams().get("redirect_uri"));
            HttpResponse<String> inUseCallback = sendCallback(
                    otherCode, otherAuth.authorizeParams().get("state"), otherAuth.stateCookieValue());
            assertThat(inUseCallback.statusCode()).isEqualTo(302);
            assertThat(inUseCallback.headers().firstValue("Location").orElse(""))
                    .isEqualTo(APP_URL + "/auth/callback?error=IDENTITY_IN_USE");
            assertThat(otherId).isNotEqualTo(userId);

            // Unlink with password succeeds -> 204
            ResponseEntity<JsonNode> unlinked = exchange(
                    HttpMethod.DELETE, "/api/v1/account/identities/google", token, null);
            assertThat(unlinked.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

            ResponseEntity<JsonNode> afterUnlink = get("/api/v1/account/identities", token);
            assertThat(afterUnlink.getBody().at("/data/identities")).isEmpty();
        }

        @Test
        void managedAccountCannotStartGoogleLink() {
            String suffix = shortId();
            String username = "managed-" + suffix;
            String password = "Managed-Pass-1!";
            createActivatedUser(username, "managed." + suffix + "@example.org", password, 1L);
            String token = login(username, password).getBody().at("/data/token").asText();

            ResponseEntity<JsonNode> response = exchange(
                    HttpMethod.POST, "/api/v1/account/identities/google", token, Map.of("password", password));
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(response.getBody().at("/error/code").asText()).isEqualTo("ACCOUNT_MANAGED");
        }

        @Test
        void authorizeEndpointEnforcesPerIpRateLimitIncludingEncodedPaths() throws Exception {
            // L4: percent-encoded path (%61uthorize) must match the same rate-limit guard as /authorize.
            authProperties.setOauthAuthorizeRateLimitPerHourPerIp(2);

            assertThat(startAuthorize("/api/v1/auth/oauth2/authorize/google").status()).isEqualTo(302);
            assertThat(startAuthorize("/api/v1/auth/oauth2/%61uthorize/google").status()).isEqualTo(302);

            HttpResponse<String> thirdEncoded = NO_REDIRECT_HTTP.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/oauth2/%61uthorize/google"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(thirdEncoded.statusCode()).isEqualTo(302);
            assertThat(thirdEncoded.headers().firstValue("Location").orElse(""))
                    .isEqualTo(APP_URL + "/auth/callback?error=RATE_LIMITED");
        }

        @Test
        void linkIntentCookieIsSingleUseAndRejectsUnverifiedGoogleEmail() throws Exception {
            String suffix = shortId();
            String username = "intentuser-" + suffix;
            String password = "Intent-Pass-1!";
            createActivatedUser(username, "intent." + suffix + "@example.org", password, null);
            String token = login(username, password).getBody().at("/data/token").asText();

            ResponseEntity<JsonNode> start = exchange(
                    HttpMethod.POST, "/api/v1/account/identities/google", token, Map.of("password", password));
            assertThat(start.getStatusCode()).isEqualTo(HttpStatus.OK);
            URI uri = URI.create(start.getBody().at("/data/authorize_url").asText());
            String pathWithQuery = uri.getRawPath() + "?" + uri.getRawQuery();
            String linkCookieVal = extractCookieValue(
                    findSetCookie(start.getHeaders().get(HttpHeaders.SET_COOKIE), "fl_oauth_link="));

            // First authorize consumes the link intent cookie
            AuthorizeResult auth = startAuthorizeWithLinkCookie(pathWithQuery, linkCookieVal);
            assertThat(auth.status()).isEqualTo(302);
            assertThat(auth.allSetCookies())
                    .anyMatch(c -> c.startsWith("fl_oauth_link=") && c.contains("Max-Age=0"));

            // Reusing the same link intent cookie on authorize must fail with error=OAUTH_FAILED
            HttpResponse<String> reused = NO_REDIRECT_HTTP.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + pathWithQuery))
                            .header("Cookie", "fl_oauth_link=" + linkCookieVal)
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(reused.statusCode()).isEqualTo(302);
            assertThat(reused.headers().firstValue("Location").orElse(""))
                    .isEqualTo(APP_URL + "/auth/callback?error=OAUTH_FAILED");

            // Completing the first link callback with email_verified=false must fail with GOOGLE_EMAIL_UNVERIFIED
            oidc.setNextUser(new FakeUser("sub-unver-" + suffix, "unver." + suffix + "@gmail.com", Boolean.FALSE, null, "en"));
            String code = oidc.issueCodeFor(
                    auth.authorizeParams().get("state"),
                    auth.authorizeParams().get("nonce"),
                    auth.authorizeParams().get("code_challenge"),
                    auth.authorizeParams().get("redirect_uri"));
            HttpResponse<String> cb = sendCallback(code, auth.authorizeParams().get("state"), auth.stateCookieValue());
            assertThat(cb.statusCode()).isEqualTo(302);
            assertThat(cb.headers().firstValue("Location").orElse(""))
                    .isEqualTo(APP_URL + "/auth/callback?error=GOOGLE_EMAIL_UNVERIFIED");
            assertThat(cb.headers().allValues("Set-Cookie"))
                    .noneMatch(c -> c.startsWith("faultlens_refresh="));
        }

        @Test
        void linkStartedBeforeRecoveryIsRefusedAtCallbackAndLeavesNoIdentity() throws Exception {
            String suffix = shortId();
            String username = "epochlink-" + suffix;
            String password = "Epoch-Link-1!";
            long userId = createActivatedUser(username, "epochlink." + suffix + "@example.org", password, null);
            String token = login(username, password).getBody().at("/data/token").asText();

            // 1. Intruder starts link flow and completes authorize redirect while epoch = 0.
            ResponseEntity<JsonNode> start = exchange(
                    HttpMethod.POST, "/api/v1/account/identities/google", token, Map.of("password", password));
            assertThat(start.getStatusCode()).isEqualTo(HttpStatus.OK);
            URI uri = URI.create(start.getBody().at("/data/authorize_url").asText());
            String linkCookieVal = extractCookieValue(
                    findSetCookie(start.getHeaders().get(HttpHeaders.SET_COOKIE), "fl_oauth_link="));
            AuthorizeResult auth = startAuthorizeWithLinkCookie(
                    uri.getRawPath() + "?" + uri.getRawQuery(), linkCookieVal);
            assertThat(auth.status()).isEqualTo(302);

            oidc.setNextUser(new FakeUser("sub-stale-link-" + suffix, "stale." + suffix + "@gmail.com",
                    Boolean.TRUE, null, "en"));
            String code = oidc.issueCodeFor(
                    auth.authorizeParams().get("state"),
                    auth.authorizeParams().get("nonce"),
                    auth.authorizeParams().get("code_challenge"),
                    auth.authorizeParams().get("redirect_uri"));

            // 2. Owner recovers the account (bumps session epoch) before the callback arrives.
            assertThat(exchange(HttpMethod.POST, "/api/v1/auth/sessions/revoke-all", token, null)
                    .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

            // 3. Stale link callback is refused like an expired intent and creates no identity row.
            HttpResponse<String> callback = sendCallback(
                    code, auth.authorizeParams().get("state"), auth.stateCookieValue());
            assertThat(callback.statusCode()).isEqualTo(302);
            assertThat(callback.headers().firstValue("Location").orElse(""))
                    .isEqualTo(APP_URL + "/auth/callback?error=OAUTH_FAILED");
            assertThat(callback.headers().allValues("Set-Cookie"))
                    .noneMatch(c -> c.startsWith("faultlens_refresh="));
            assertThat(owner.queryForObject("SELECT count(*) FROM user_identities WHERE user_id = ?",
                    Integer.class, userId)).isZero();
        }

        @Test
        void googleSignInRacingRecoveryCannotYieldUsableSession() throws Exception {
            authProperties.setRegistrationEnabled(false);

            // 1. Recovery runs while the OIDC token exchange is in flight (before resolve starts):
            //    foreign identity is deleted, callback refuses sign-in with no refresh cookie.
            String suffix1 = shortId();
            String password = "Google-Race-1!";
            long user1 = createActivatedUser("gsr1-" + suffix1, "gsr1." + suffix1 + "@example.org", password, null);
            String token1 = login("gsr1-" + suffix1, password).getBody().at("/data/token").asText();
            String sub1 = "sub-gsr1-" + suffix1;
            String foreignEmail1 = "intruder1." + suffix1 + "@gmail.com";
            owner.update("INSERT INTO user_identities (user_id, provider, subject, email) VALUES (?, 'google', ?, ?)",
                    user1, sub1, foreignEmail1);

            oidc.setNextUser(new FakeUser(sub1, foreignEmail1, Boolean.TRUE, null, "en"));
            AuthorizeResult auth1 = startAuthorize("/api/v1/auth/oauth2/authorize/google");
            String code1 = oidc.issueCodeFor(
                    auth1.authorizeParams().get("state"),
                    auth1.authorizeParams().get("nonce"),
                    auth1.authorizeParams().get("code_challenge"),
                    auth1.authorizeParams().get("redirect_uri"));

            CountDownLatch tokenEntered = new CountDownLatch(1);
            CountDownLatch allowTokenReturn = new CountDownLatch(1);
            oidc.pauseTokenExchange(tokenEntered, allowTokenReturn);
            CompletableFuture<HttpResponse<String>> cb1Future = CompletableFuture.supplyAsync(() -> {
                try {
                    return sendCallback(code1, auth1.authorizeParams().get("state"), auth1.stateCookieValue());
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            });
            assertThat(tokenEntered.await(20, TimeUnit.SECONDS)).isTrue();

            assertThat(exchange(HttpMethod.POST, "/api/v1/auth/sessions/revoke-all", token1, null)
                    .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
            allowTokenReturn.countDown();

            HttpResponse<String> cb1 = cb1Future.get(20, TimeUnit.SECONDS);
            assertThat(cb1.statusCode()).isEqualTo(302);
            assertThat(cb1.headers().firstValue("Location").orElse(""))
                    .isEqualTo(APP_URL + "/auth/callback?error=REGISTRATION_DISABLED");
            assertThat(cb1.headers().allValues("Set-Cookie"))
                    .noneMatch(c -> c.startsWith("faultlens_refresh="));
            assertThat(owner.queryForObject("SELECT count(*) FROM user_identities WHERE user_id = ?",
                    Integer.class, user1)).isZero();

            // 2. Recovery runs AFTER GoogleAccountLinker.resolve commits under the user row lock
            //    (capturing epoch 0) and BEFORE OAuthSuccessHandler issues the refresh cookie:
            //    the issued cookie is bound to epoch 0 and rejected with 401 at /auth/refresh.
            String suffix2 = shortId();
            long user2 = createActivatedUser("gsr2-" + suffix2, "gsr2." + suffix2 + "@example.org", password, null);
            String token2 = login("gsr2-" + suffix2, password).getBody().at("/data/token").asText();
            String sub2 = "sub-gsr2-" + suffix2;
            String foreignEmail2 = "intruder2." + suffix2 + "@gmail.com";
            owner.update("INSERT INTO user_identities (user_id, provider, subject, email) VALUES (?, 'google', ?, ?)",
                    user2, sub2, foreignEmail2);

            oidc.setNextUser(new FakeUser(sub2, foreignEmail2, Boolean.TRUE, null, "en"));
            AuthorizeResult auth2 = startAuthorize("/api/v1/auth/oauth2/authorize/google");
            String code2 = oidc.issueCodeFor(
                    auth2.authorizeParams().get("state"),
                    auth2.authorizeParams().get("nonce"),
                    auth2.authorizeParams().get("code_challenge"),
                    auth2.authorizeParams().get("redirect_uri"));

            CountDownLatch resolveDone = new CountDownLatch(1);
            CountDownLatch allowIssue = new CountDownLatch(1);
            doAnswer(inv -> {
                LinkResult result = (LinkResult) inv.callRealMethod();
                resolveDone.countDown();
                assertThat(allowIssue.await(20, TimeUnit.SECONDS)).isTrue();
                return result;
            }).when(googleAccountLinker).resolve(any());

            CompletableFuture<HttpResponse<String>> cb2Future = CompletableFuture.supplyAsync(() -> {
                try {
                    return sendCallback(code2, auth2.authorizeParams().get("state"), auth2.stateCookieValue());
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            });
            assertThat(resolveDone.await(20, TimeUnit.SECONDS)).isTrue();

            assertThat(exchange(HttpMethod.POST, "/api/v1/auth/sessions/revoke-all", token2, null)
                    .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
            allowIssue.countDown();

            HttpResponse<String> cb2 = cb2Future.get(20, TimeUnit.SECONDS);
            assertThat(cb2.statusCode()).isEqualTo(302);
            String staleRefresh = findSetCookie(cb2.headers().allValues("Set-Cookie"), "faultlens_refresh=");
            HttpResponse<String> refreshed = NO_REDIRECT_HTTP.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/refresh"))
                            .header("Cookie", "faultlens_refresh=" + extractCookieValue(staleRefresh))
                            .POST(HttpRequest.BodyPublishers.noBody())
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(refreshed.statusCode()).isEqualTo(401);
            assertThat(owner.queryForObject("SELECT count(*) FROM user_identities WHERE user_id = ?",
                    Integer.class, user2)).isZero();
        }

        @Test
        void tokenEndpoint503WithRetryAfterFailsFastWithoutRetry() throws Exception {
            oidc.failTokenEndpoint(503, "30");

            AuthorizeResult auth = startAuthorize("/api/v1/auth/oauth2/authorize/google");
            String code = oidc.issueCodeFor(
                    auth.authorizeParams().get("state"),
                    auth.authorizeParams().get("nonce"),
                    auth.authorizeParams().get("code_challenge"),
                    auth.authorizeParams().get("redirect_uri"));

            long started = System.nanoTime();
            HttpResponse<String> callback = sendCallback(
                    code, auth.authorizeParams().get("state"), auth.stateCookieValue());
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

            assertThat(callback.statusCode()).isEqualTo(302);
            assertThat(callback.headers().firstValue("Location").orElse(""))
                    .isEqualTo(APP_URL + "/auth/callback?error=OAUTH_FAILED");
            assertThat(callback.headers().allValues("Set-Cookie"))
                    .noneMatch(c -> c.startsWith("faultlens_refresh="));
            assertThat(elapsedMs).isLessThan(5_000L);
            assertThat(oidc.tokenEndpointCalls()).isEqualTo(1);
        }

        private AuthorizeResult startAuthorize(String pathAndQuery) throws Exception {
            return startAuthorizeWithLinkCookie(pathAndQuery, null);
        }

        private AuthorizeResult startAuthorizeWithLinkCookie(String pathAndQuery, String linkCookieValue)
                throws Exception {
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + pathAndQuery))
                    .GET();
            if (linkCookieValue != null && !linkCookieValue.isBlank()) {
                req.header("Cookie", "fl_oauth_link=" + linkCookieValue);
            }
            HttpResponse<String> resp = NO_REDIRECT_HTTP.send(req.build(), HttpResponse.BodyHandlers.ofString());
            String location = resp.headers().firstValue("Location").orElse("");
            List<String> cookies = resp.headers().allValues("Set-Cookie");
            boolean noJsession = cookies.stream().noneMatch(c -> c.startsWith("JSESSIONID="));
            String stateCookie = cookies.stream()
                    .filter(c -> c.startsWith("fl_oauth_state="))
                    .findFirst().orElse("");
            return new AuthorizeResult(
                    resp.statusCode(),
                    location,
                    parseQuery(URI.create(location).getRawQuery()),
                    stateCookie,
                    extractCookieValue(stateCookie),
                    noJsession,
                    cookies);
        }

        private HttpResponse<String> sendCallback(String code, String state, String stateCookieValue) throws Exception {
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create("http://localhost:" + port
                    + "/api/v1/auth/oauth2/callback/google?code=" + code + "&state=" + state))
                    .GET();
            if (stateCookieValue != null && !stateCookieValue.isBlank()) {
                req.header("Cookie", "fl_oauth_state=" + stateCookieValue);
            }
            return NO_REDIRECT_HTTP.send(req.build(), HttpResponse.BodyHandlers.ofString());
        }

        private long createActivatedUser(String username, String email, String rawPassword, Long managedByWorkspaceId) {
            long id = owner.queryForObject(
                    "INSERT INTO users (username, password, email, role, activated_at, email_verified_at, locale, managed_by_workspace_id) "
                            + "VALUES (?, ?, ?, 'VIEWER', now(), now(), 'en', ?) RETURNING id",
                    Long.class, username, passwordEncoder.encode(rawPassword), email, managedByWorkspaceId);
            createdUsers.add(id);
            return id;
        }

        private void clearOAuthRedisState() {
            for (String pattern : List.of(
                    "faultlens:oauth-authz-req:*",
                    "faultlens:oauth-link-intent:*",
                    "faultlens:auth-rate:oauth-authorize-ip:*",
                    "faultlens:login-failures:*",
                    "faultlens:refresh*")) {
                Set<String> keys = redis.keys(pattern);
                if (keys != null && !keys.isEmpty()) {
                    redis.delete(keys);
                }
            }
        }
    }

    private record AuthorizeResult(
            int status,
            String location,
            Map<String, String> authorizeParams,
            String stateCookie,
            String stateCookieValue,
            boolean noJsessionId,
            List<String> allSetCookies) {
    }

    private record FakeUser(String sub, String email, Object emailVerified, String hd, String locale) {
    }

    private record TokenOverrides(
            String nonceOverride, String audienceOverride, String issuerOverride, boolean badSignature) {
        static final TokenOverrides NONE = new TokenOverrides(null, null, null, false);
    }

    private record IssuedCode(
            String state,
            String nonce,
            String codeChallenge,
            String redirectUri,
            FakeUser user,
            TokenOverrides overrides) {
    }

    /**
     * Minimal in-process OIDC provider (JDK HttpServer) serving discovery, RSA JWKS, token
     * exchange with strict PKCE S256 verification and RS256 ID token signing, and token-bound
     * {@code /userinfo}.
     */
    private static final class FakeOidcProvider {
        private final HttpServer server;
        private final KeyPair rsaKeys;
        private final KeyPair rogueRsaKeys;
        private final String kid = "test-kid-1";
        private final Map<String, IssuedCode> codes = new ConcurrentHashMap<>();
        private final Map<String, FakeUser> accessTokens = new ConcurrentHashMap<>();
        private final AtomicReference<FakeUser> nextUser = new AtomicReference<>(
                new FakeUser("default-sub", "default@gmail.com", Boolean.TRUE, null, "en"));
        private final AtomicReference<TokenOverrides> nextOverrides = new AtomicReference<>(TokenOverrides.NONE);
        private final AtomicReference<String> lastVerifiedCodeVerifier = new AtomicReference<>();
        private final AtomicInteger tokenEndpointCalls = new AtomicInteger();
        private record TokenError(int status, String retryAfter) {
        }

        private final AtomicReference<CountDownLatch> tokenEntered = new AtomicReference<>();
        private final AtomicReference<CountDownLatch> allowTokenReturn = new AtomicReference<>();
        private final AtomicReference<TokenError> tokenError = new AtomicReference<>();

        FakeOidcProvider() throws Exception {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            this.rsaKeys = gen.generateKeyPair();
            this.rogueRsaKeys = gen.generateKeyPair();
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/.well-known/openid-configuration", this::handleDiscovery);
            server.createContext("/jwks", this::handleJwks);
            server.createContext("/token", this::handleToken);
            server.createContext("/userinfo", this::handleUserInfo);
        }

        void start() {
            server.start();
        }

        void stop() {
            server.stop(0);
        }

        void reset() {
            codes.clear();
            accessTokens.clear();
            nextOverrides.set(TokenOverrides.NONE);
            lastVerifiedCodeVerifier.set(null);
            tokenEndpointCalls.set(0);
            tokenEntered.set(null);
            allowTokenReturn.set(null);
            tokenError.set(null);
        }

        void failTokenEndpoint(int status, String retryAfter) {
            tokenError.set(new TokenError(status, retryAfter));
        }

        void pauseTokenExchange(CountDownLatch entered, CountDownLatch allowReturn) {
            tokenEntered.set(entered);
            allowTokenReturn.set(allowReturn);
        }

        void setNextUser(FakeUser user) {
            nextUser.set(user);
        }

        void setTokenOverrides(TokenOverrides overrides) {
            nextOverrides.set(overrides == null ? TokenOverrides.NONE : overrides);
        }

        String issuerUri() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        String lastVerifiedCodeVerifier() {
            return lastVerifiedCodeVerifier.get();
        }

        int tokenEndpointCalls() {
            return tokenEndpointCalls.get();
        }

        String issueCodeFor(String state, String nonce, String codeChallenge, String redirectUri) {
            String code = "code-" + UUID.randomUUID();
            codes.put(code, new IssuedCode(
                    state, nonce, codeChallenge, redirectUri, nextUser.get(), nextOverrides.get()));
            return code;
        }

        private void handleDiscovery(HttpExchange exchange) throws IOException {
            String base = issuerUri();
            Map<String, Object> doc = Map.of(
                    "issuer", base,
                    "authorization_endpoint", base + "/authorize",
                    "token_endpoint", base + "/token",
                    "jwks_uri", base + "/jwks",
                    "userinfo_endpoint", base + "/userinfo",
                    "response_types_supported", List.of("code"),
                    "subject_types_supported", List.of("public"),
                    "id_token_signing_alg_values_supported", List.of("RS256"));
            writeJson(exchange, 200, doc);
        }

        private void handleJwks(HttpExchange exchange) throws IOException {
            RSAPublicKey pub = (RSAPublicKey) rsaKeys.getPublic();
            Map<String, Object> jwk = Map.of(
                    "kty", "RSA",
                    "kid", kid,
                    "use", "sig",
                    "alg", "RS256",
                    "n", base64UrlUnsigned(pub.getModulus().toByteArray()),
                    "e", base64UrlUnsigned(pub.getPublicExponent().toByteArray()));
            writeJson(exchange, 200, Map.of("keys", List.of(jwk)));
        }

        private void handleToken(HttpExchange exchange) throws IOException {
            tokenEndpointCalls.incrementAndGet();
            TokenError error = tokenError.get();
            if (error != null) {
                exchange.getRequestBody().readAllBytes();
                if (error.retryAfter() != null) {
                    exchange.getResponseHeaders().set("Retry-After", error.retryAfter());
                }
                writeJson(exchange, error.status(), Map.of("error", "temporarily_unavailable"));
                return;
            }
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, String> form = parseQuery(body);
            String code = form.get("code");
            String codeVerifier = form.get("code_verifier");
            IssuedCode issued = code == null ? null : codes.remove(code);
            if (issued == null || codeVerifier == null || !matchesS256(codeVerifier, issued.codeChallenge())) {
                writeJson(exchange, 400, Map.of("error", "invalid_grant"));
                return;
            }
            lastVerifiedCodeVerifier.set(codeVerifier);

            CountDownLatch entered = tokenEntered.getAndSet(null);
            CountDownLatch allow = allowTokenReturn.getAndSet(null);
            if (entered != null && allow != null) {
                entered.countDown();
                try {
                    allow.await(20, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }

            FakeUser user = issued.user();
            TokenOverrides ov = issued.overrides();
            Instant now = Instant.now();
            var builder = Jwts.builder()
                    .header().keyId(kid).and()
                    .issuer(ov.issuerOverride() != null ? ov.issuerOverride() : issuerUri())
                    .subject(user.sub())
                    .audience().add(ov.audienceOverride() != null ? ov.audienceOverride() : CLIENT_ID).and()
                    .issuedAt(Date.from(now))
                    .expiration(Date.from(now.plusSeconds(300)))
                    .claim("nonce", ov.nonceOverride() != null ? ov.nonceOverride() : issued.nonce())
                    .claim("email", user.email())
                    .claim("email_verified", user.emailVerified());
            if (user.hd() != null) {
                builder.claim("hd", user.hd());
            }
            if (user.locale() != null) {
                builder.claim("locale", user.locale());
            }
            KeyPair signingKeys = ov.badSignature() ? rogueRsaKeys : rsaKeys;
            String idToken = builder.signWith(signingKeys.getPrivate(), Jwts.SIG.RS256).compact();

            String accessToken = "fake-access-token-" + UUID.randomUUID();
            accessTokens.put(accessToken, user);
            writeJson(exchange, 200, Map.of(
                    "access_token", accessToken,
                    "token_type", "Bearer",
                    "expires_in", 300,
                    "scope", "openid email profile",
                    "id_token", idToken));
        }

        private void handleUserInfo(HttpExchange exchange) throws IOException {
            String authz = exchange.getRequestHeaders().getFirst("Authorization");
            String token = (authz != null && authz.startsWith("Bearer ")) ? authz.substring("Bearer ".length()) : null;
            FakeUser user = token == null ? null : accessTokens.get(token);
            if (user == null) {
                writeJson(exchange, 401, Map.of("error", "invalid_token"));
                return;
            }
            Map<String, Object> info = new HashMap<>();
            info.put("sub", user.sub());
            info.put("email", user.email());
            info.put("email_verified", user.emailVerified());
            if (user.locale() != null) {
                info.put("locale", user.locale());
            }
            writeJson(exchange, 200, info);
        }

        private static boolean matchesS256(String verifier, String expectedChallenge) {
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
                String actual = Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
                return actual.equals(expectedChallenge);
            } catch (Exception ex) {
                return false;
            }
        }

        private static String base64UrlUnsigned(byte[] bytes) {
            int start = (bytes.length > 1 && bytes[0] == 0) ? 1 : 0;
            byte[] unsigned = new byte[bytes.length - start];
            System.arraycopy(bytes, start, unsigned, 0, unsigned.length);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(unsigned);
        }

        private static void writeJson(HttpExchange exchange, int status, Object body) throws IOException {
            byte[] json = JSON.writeValueAsBytes(body);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, json.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(json);
            }
        }
    }

    private static String findSetCookie(List<String> headers, String prefix) {
        assertThat(headers).isNotNull();
        return headers.stream()
                .filter(c -> c.startsWith(prefix))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Expected Set-Cookie starting with " + prefix + " in " + headers));
    }

    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> result = new HashMap<>();
        if (raw == null || raw.isBlank()) {
            return result;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                result.put(k, v);
            }
        }
        return result;
    }

    private static String extractCookieValue(String setCookieHeader) {
        if (setCookieHeader == null || setCookieHeader.isBlank()) {
            return "";
        }
        int eq = setCookieHeader.indexOf('=');
        if (eq < 0) {
            return "";
        }
        int semi = setCookieHeader.indexOf(';', eq + 1);
        return semi < 0 ? setCookieHeader.substring(eq + 1) : setCookieHeader.substring(eq + 1, semi);
    }

    private static String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }
}
