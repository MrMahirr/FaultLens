package com.faultlens.api.security;

import static org.assertj.core.api.Assertions.assertThat;

import tools.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class JwtAuthFilterTest {
    private static final String SECRET = "faultlens-test-secret-needs-at-least-256-bits-value";

    private final JwtService jwtService = new JwtService(SECRET, 60_000);
    private final JwtAuthFilter filter = new JwtAuthFilter(jwtService, new ObjectMapper());

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void authenticatesRegularToken() throws Exception {
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request("GET", "/api/v1/logs", jwtService.generateToken(1L, "admin", List.of("ADMIN"))),
                new MockHttpServletResponse(), chain);

        assertThat(chain.getRequest()).isNotNull();
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        assertThat(authentication.getName()).isEqualTo("admin");
        assertThat(authentication.getPrincipal()).isEqualTo(new CurrentUser(1L, "admin"));
    }

    @Test
    void onlyTheGlobalAdminRoleMakesAPlatformAdmin() throws Exception {
        authenticate(jwtService.generateToken(1L, "admin", List.of("ADMIN")));
        assertThat(SecurityContextHolder.getContext().getAuthentication().getAuthorities())
                .extracting(Object::toString).containsExactlyInAnyOrder("ROLE_ADMIN", "ROLE_PLATFORM_ADMIN");

        for (String role : List.of("EDITOR", "VIEWER")) {
            SecurityContextHolder.clearContext();
            authenticate(jwtService.generateToken(2L, "user", List.of(role)));
            assertThat(SecurityContextHolder.getContext().getAuthentication().getAuthorities())
                    .extracting(Object::toString).containsExactly("ROLE_" + role);
        }
    }

    private void authenticate(String token) throws Exception {
        filter.doFilter(request("GET", "/api/v1/platform/users", token), new MockHttpServletResponse(),
                new MockFilterChain());
    }

    @Test
    void legacyUsernameSubjectIsNotAuthenticated() throws Exception {
        assertUnauthenticated(legacyToken());
    }

    @Test
    void nonPositiveSubjectIsNotAuthenticated() throws Exception {
        assertUnauthenticated(token("0", true));
    }

    @Test
    void missingUsernameClaimIsNotAuthenticated() throws Exception {
        assertUnauthenticated(token("1", false));
    }

    @Test
    void blocksApiAccessWhilePasswordChangeIsPending() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request("GET", "/api/v1/logs", restrictedToken()), response, chain);

        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("PASSWORD_CHANGE_REQUIRED");
    }

    @Test
    void allowsPasswordChangeEndpointsWhilePasswordChangeIsPending() throws Exception {
        for (String[] endpoint : new String[][] {
                {"PUT", "/api/v1/auth/password"}, {"GET", "/api/v1/auth/profile"}, {"POST", "/api/v1/auth/refresh"}}) {
            MockFilterChain chain = new MockFilterChain();

            filter.doFilter(request(endpoint[0], endpoint[1], restrictedToken()), new MockHttpServletResponse(), chain);

            assertThat(chain.getRequest()).as("%s %s", endpoint[0], endpoint[1]).isNotNull();
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void doesNotAllowProfileUpdateWhilePasswordChangeIsPending() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request("PUT", "/api/v1/auth/profile", restrictedToken()), response, chain);

        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    void aRequestAuthenticatedByAnApiKeyStaysWithTheKey() throws Exception {
        var key = new UsernamePasswordAuthenticationToken("api-key:ci", null, List.of());
        SecurityContextHolder.getContext().setAuthentication(key);
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request("POST", "/api/v1/deployments", jwtService.generateToken(1L, "admin", List.of("ADMIN"))),
                new MockHttpServletResponse(), chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isSameAs(key);
    }

    private String restrictedToken() {
        return jwtService.generateToken(1L, "admin", List.of("ADMIN"), true);
    }

    private static String legacyToken() {
        return token("admin", false);
    }

    private void assertUnauthenticated(String token) throws Exception {
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request("GET", "/api/v1/logs", token), new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isNotNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        SecurityContextHolder.clearContext();
    }

    private static String token(String subject, boolean includeUsername) {
        var key = io.jsonwebtoken.security.Keys.hmacShaKeyFor(SECRET.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var builder = io.jsonwebtoken.Jwts.builder().subject(subject).claim("roles", List.of("ADMIN"));
        if (includeUsername) {
            builder.claim("username", "admin");
        }
        return builder.issuedAt(new java.util.Date())
                .expiration(new java.util.Date(System.currentTimeMillis() + 60_000))
                .signWith(key, io.jsonwebtoken.Jwts.SIG.HS256).compact();
    }

    private static MockHttpServletRequest request(String method, String uri, String token) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.addHeader("Authorization", "Bearer " + token);
        return request;
    }
}
