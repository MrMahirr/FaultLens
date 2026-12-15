package com.faultlens.api.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.faultlens.api.security.JwtService;
import com.faultlens.api.workspace.MembershipService;
import com.faultlens.api.workspace.ProjectAccess;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.socket.WebSocketHandler;

class JwtHandshakeInterceptorTest {
    private static final String SECRET = "faultlens-test-secret-needs-at-least-256-bits-value";

    private final JwtService jwtService = new JwtService(SECRET, 60_000);
    private final MembershipService memberships = mock(MembershipService.class);
    private final JwtHandshakeInterceptor interceptor = new JwtHandshakeInterceptor(jwtService, memberships);

    @BeforeEach
    void adminMayUseProjectSeven() {
        when(memberships.access(1L, 7L)).thenReturn(Optional.of(new ProjectAccess(3L, 7L, "VIEWER")));
    }

    @Test
    void acceptsValidBearerTokenAndStoresSessionAttributes() {
        String token = jwtService.generateToken(1L, "admin", List.of("ADMIN"));
        Map<String, Object> attributes = new HashMap<>();
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();

        boolean allowed = interceptor.beforeHandshake(
                request("bearer, " + token), new ServletServerHttpResponse(servletResponse),
                mock(WebSocketHandler.class), attributes);

        assertThat(allowed).isTrue();
        assertThat(attributes).containsEntry(JwtHandshakeInterceptor.ATTR_USERNAME, "admin");
        assertThat(attributes).containsEntry(JwtHandshakeInterceptor.ATTR_USER_ID, 1L);
        assertThat(attributes).containsEntry(JwtHandshakeInterceptor.ATTR_PROJECT_ID, 7L);
        assertThat((Long) attributes.get(JwtHandshakeInterceptor.ATTR_EXPIRES_AT))
                .isGreaterThan(System.currentTimeMillis());
    }

    @Test
    void acceptsAHandshakeWithoutQueryAsAProjectlessSession() {
        String token = jwtService.generateToken(1L, "admin", List.of("ADMIN"));
        Map<String, Object> attributes = new HashMap<>();

        boolean allowed = interceptor.beforeHandshake(request("bearer, " + token, null),
                new ServletServerHttpResponse(new MockHttpServletResponse()), mock(WebSocketHandler.class), attributes);

        assertThat(allowed).isTrue();
        assertThat(attributes).containsEntry(JwtHandshakeInterceptor.ATTR_USER_ID, 1L)
                .doesNotContainKey(JwtHandshakeInterceptor.ATTR_PROJECT_ID);
    }

    @Test
    void rejectsAMissingOrInvalidProject() {
        for (String query : new String[] {"project=", "project=abc", "project=0", "project=-7", "project=%2B7",
                "project=99999999999999999999", "project=7&project=8", "Project=7"}) {
            assertRejectedWithToken(query, HttpStatus.BAD_REQUEST);
        }
    }

    @Test
    void rejectsAProjectTheUserCannotUse() {
        assertRejectedWithToken("project=8", HttpStatus.FORBIDDEN);
    }

    private void assertRejectedWithToken(String query, HttpStatus expected) {
        String token = jwtService.generateToken(1L, "admin", List.of("ADMIN"));
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();
        Map<String, Object> attributes = new HashMap<>();

        boolean allowed = interceptor.beforeHandshake(request("bearer, " + token, query),
                new ServletServerHttpResponse(servletResponse), mock(WebSocketHandler.class), attributes);

        assertThat(allowed).as("query %s", query).isFalse();
        assertThat(servletResponse.getStatus()).as("query %s", query).isEqualTo(expected.value());
        assertThat(attributes).isEmpty();
    }

    @Test
    void rejectsHandshakeWithoutToken() {
        assertRejected(request(null));
    }

    @Test
    void rejectsBearerProtocolWithoutTokenValue() {
        assertRejected(request("bearer"));
    }

    @Test
    void rejectsInvalidToken() {
        assertRejected(request("bearer, not-a-jwt"));
    }

    @Test
    void rejectsTokenSignedWithAnotherSecret() {
        JwtService other = new JwtService("another-secret-that-is-also-at-least-256-bits-long", 60_000);
        assertRejected(request("bearer, " + other.generateToken(1L, "admin", List.of("ADMIN"))));
    }

    @Test
    void rejectsExpiredToken() {
        JwtService shortLived = new JwtService(SECRET, -1_000);
        assertRejected(request("bearer, " + shortLived.generateToken(1L, "admin", List.of("ADMIN"))));
    }

    @Test
    void rejectsTokenWithPendingPasswordChange() {
        String token = jwtService.generateToken(1L, "admin", List.of("ADMIN"), true);
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();

        boolean allowed = interceptor.beforeHandshake(
                request("bearer, " + token), new ServletServerHttpResponse(servletResponse),
                mock(WebSocketHandler.class), new HashMap<>());

        assertThat(allowed).isFalse();
        assertThat(servletResponse.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
    }

    @Test
    void rejectsLegacyUsernameSubject() {
        assertRejected(request("bearer, " + legacyToken()));
    }

    private static String legacyToken() {
        var key = io.jsonwebtoken.security.Keys.hmacShaKeyFor(SECRET.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return io.jsonwebtoken.Jwts.builder().subject("admin").claim("roles", List.of("ADMIN"))
                .issuedAt(new java.util.Date()).expiration(new java.util.Date(System.currentTimeMillis() + 60_000))
                .signWith(key, io.jsonwebtoken.Jwts.SIG.HS256).compact();
    }

    @Test
    void extractsTokenRegardlessOfProtocolOrder() {
        assertThat(JwtHandshakeInterceptor.extractToken(request("v1.logs, bearer, abc.def.ghi")))
                .contains("abc.def.ghi");
    }

    private void assertRejected(ServletServerHttpRequest request) {
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();
        Map<String, Object> attributes = new HashMap<>();

        boolean allowed = interceptor.beforeHandshake(
                request, new ServletServerHttpResponse(servletResponse), mock(WebSocketHandler.class), attributes);

        assertThat(allowed).isFalse();
        assertThat(servletResponse.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
        assertThat(attributes).isEmpty();
    }

    private static ServletServerHttpRequest request(String protocolHeader) {
        return request(protocolHeader, "project=7");
    }

    private static ServletServerHttpRequest request(String protocolHeader, String query) {
        MockHttpServletRequest servletRequest = new MockHttpServletRequest("GET", "/ws/logs");
        servletRequest.setQueryString(query);
        if (protocolHeader != null) {
            servletRequest.addHeader("Sec-WebSocket-Protocol", protocolHeader);
        }
        return new ServletServerHttpRequest(servletRequest);
    }
}
