package com.faultlens.api.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;

import com.faultlens.api.security.JwtService;
import com.faultlens.api.workspace.MembershipService;
import com.faultlens.api.workspace.UserProject;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;

class WebSocketIntegrationTest {
    private static final long PROJECT = 7L;

    private LogWebSocketHandler handler;
    private WebSocketConfig config;
    private ProjectSessions sessions;
    private SessionAccessGuard accessGuard;
    private MembershipService memberships;

    @BeforeEach
    void setUp() {
        memberships = mock(MembershipService.class);
        // Everyone may use the project they connected to, unless a test says otherwise.
        when(memberships.withAccess(anyCollection())).thenAnswer(inv -> Set.copyOf(inv.<Collection<UserProject>>getArgument(0)));
        sessions = new ProjectSessions();
        accessGuard = new SessionAccessGuard(sessions, memberships);
        handler = new LogWebSocketHandler(sessions, accessGuard, 2); // Limit set to 2 for easy testing
        JwtService jwtService = new JwtService("faultlens-test-secret-needs-at-least-256-bits-value", 60_000);
        config = new WebSocketConfig(handler, jwtService, memberships, 2, "http://localhost:3000");
    }

    /** The attributes a completed handshake leaves on the session. */
    private static Map<String, Object> attributes(long userId, long projectId) {
        return new HashMap<>(Map.of(
                JwtHandshakeInterceptor.ATTR_USER_ID, userId, JwtHandshakeInterceptor.ATTR_PROJECT_ID, projectId));
    }

    private static WebSocketSession open(String id, long userId, long projectId) {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(id);
        when(session.isOpen()).thenReturn(true);
        when(session.getAttributes()).thenReturn(attributes(userId, projectId));
        return session;
    }

    @Test
    void connectionEstablishmentDecoratesAndStoresSession() throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getAttributes()).thenReturn(attributes(1L, PROJECT));
        when(session.getId()).thenReturn("sess-1");
        when(session.isOpen()).thenReturn(true);

        handler.afterConnectionEstablished(session);

        assertThat(handler.getActiveConnectionCount()).isEqualTo(1);
    }

    @Test
    void connectionRejectsBeyondMaxConnections() throws Exception {
        WebSocketSession session1 = mock(WebSocketSession.class);
        when(session1.getAttributes()).thenReturn(attributes(1L, PROJECT));
        when(session1.getId()).thenReturn("sess-1");
        when(session1.isOpen()).thenReturn(true);

        WebSocketSession session2 = mock(WebSocketSession.class);
        when(session2.getAttributes()).thenReturn(attributes(1L, PROJECT));
        when(session2.getId()).thenReturn("sess-2");
        when(session2.isOpen()).thenReturn(true);

        WebSocketSession session3 = mock(WebSocketSession.class);
        when(session3.getAttributes()).thenReturn(attributes(1L, PROJECT));
        when(session3.getId()).thenReturn("sess-3");
        when(session3.isOpen()).thenReturn(true);

        handler.afterConnectionEstablished(session1);
        handler.afterConnectionEstablished(session2);
        
        // This third one should be rejected immediately
        handler.afterConnectionEstablished(session3);

        verify(session3).close(eq(CloseStatus.POLICY_VIOLATION.withReason("Max connection limit reached")));
        assertThat(handler.getActiveConnectionCount()).isEqualTo(2);
    }

    @Test
    void afterConnectionClosedRemovesSession() throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getAttributes()).thenReturn(attributes(1L, PROJECT));
        when(session.getId()).thenReturn("sess-1");
        when(session.isOpen()).thenReturn(true);

        handler.afterConnectionEstablished(session);
        assertThat(handler.getActiveConnectionCount()).isEqualTo(1);

        handler.afterConnectionClosed(session, CloseStatus.NORMAL);
        assertThat(handler.getActiveConnectionCount()).isEqualTo(0);
    }

    @Test
    void handshakeInterceptorRejectsWhenLimitReached() throws Exception {
        ServerHttpRequest request = mock(ServerHttpRequest.class);
        ServerHttpResponse response = mock(ServerHttpResponse.class);
        WebSocketHandler wsHandler = mock(WebSocketHandler.class);
        Map<String, Object> attributes = new HashMap<>();

        WebSocketConfig.HandshakeLimitInterceptor interceptor = config.new HandshakeLimitInterceptor();

        // 1. Connection count is 0, should allow
        boolean allowed = interceptor.beforeHandshake(request, response, wsHandler, attributes);
        assertThat(allowed).isTrue();

        // 2. Add 2 connections to reach limit
        WebSocketSession session1 = mock(WebSocketSession.class);
        when(session1.getAttributes()).thenReturn(attributes(1L, PROJECT));
        when(session1.getId()).thenReturn("sess-1");
        when(session1.isOpen()).thenReturn(true);
        WebSocketSession session2 = mock(WebSocketSession.class);
        when(session2.getAttributes()).thenReturn(attributes(1L, PROJECT));
        when(session2.getId()).thenReturn("sess-2");
        when(session2.isOpen()).thenReturn(true);

        handler.afterConnectionEstablished(session1);
        handler.afterConnectionEstablished(session2);

        // 3. Connection count is at limit (2), should reject
        boolean blocked = interceptor.beforeHandshake(request, response, wsHandler, attributes);
        assertThat(blocked).isFalse();
        verify(response).setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void heartbeatClosesSessionsWithExpiredToken() throws Exception {
        WebSocketSession expired = mock(WebSocketSession.class);
        when(expired.getId()).thenReturn("expired");
        when(expired.isOpen()).thenReturn(true);
        Map<String, Object> expiredAttributes = attributes(1L, PROJECT);
        expiredAttributes.put(JwtHandshakeInterceptor.ATTR_EXPIRES_AT, System.currentTimeMillis() - 1_000);
        when(expired.getAttributes()).thenReturn(expiredAttributes);

        WebSocketSession valid = mock(WebSocketSession.class);
        when(valid.getId()).thenReturn("valid");
        when(valid.isOpen()).thenReturn(true);
        Map<String, Object> validAttributes = attributes(1L, PROJECT);
        validAttributes.put(JwtHandshakeInterceptor.ATTR_EXPIRES_AT, System.currentTimeMillis() + 60_000);
        when(valid.getAttributes()).thenReturn(validAttributes);

        handler.afterConnectionEstablished(expired);
        handler.afterConnectionEstablished(valid);

        handler.sendHeartbeats();

        verify(expired).close(LogWebSocketHandler.TOKEN_EXPIRED);
        verify(valid, never()).close(any(CloseStatus.class));
        assertThat(handler.getActiveConnectionCount()).isEqualTo(1);
    }

    @Test
    void handlerAdvertisesBearerSubProtocol() {
        assertThat(handler.getSubProtocols()).containsExactly("bearer");
    }

    @Test
    void sessionWithoutAUserIsRefused() throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn("no-user");
        when(session.isOpen()).thenReturn(true);

        handler.afterConnectionEstablished(session);

        verify(session).close(CloseStatus.POLICY_VIOLATION.withReason("User required"));
        assertThat(handler.getActiveConnectionCount()).isZero();
    }

    /** What a handshake without a project leaves on the session. */
    private static WebSocketSession openWithoutProject(String id, long userId) {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(id);
        when(session.isOpen()).thenReturn(true);
        when(session.getAttributes()).thenReturn(new HashMap<>(Map.of(JwtHandshakeInterceptor.ATTR_USER_ID, userId)));
        return session;
    }

    @Test
    void sessionWithoutAProjectReceivesOnlyMessagesAddressedToItsUser() throws Exception {
        // Room for a third session: the one of another user proves that its message was sent at all.
        LogWebSocketHandler handler = new LogWebSocketHandler(sessions, accessGuard, 3);
        WebSocketSession projectless = openWithoutProject("settings", 1L);
        WebSocketSession inProject = open("project", 1L, PROJECT);
        WebSocketSession otherUser = openWithoutProject("settings-of-another-user", 2L);
        handler.afterConnectionEstablished(projectless);
        handler.afterConnectionEstablished(inProject);
        handler.afterConnectionEstablished(otherUser);

        handler.sendToProject(PROJECT, "project-log");
        handler.sendToUserInProject(PROJECT, 1L, "assigned");
        handler.sendToUser(1L, "test");
        handler.sendToUser(2L, "someone-elses");

        // Positive controls first: every message was delivered to the session it is meant for, so the
        // never() checks below prove it was held back from the projectless one and not merely late.
        verify(projectless, timeout(5_000)).sendMessage(new TextMessage("test"));
        verify(inProject, timeout(5_000)).sendMessage(new TextMessage("project-log"));
        verify(inProject, timeout(5_000)).sendMessage(new TextMessage("assigned"));
        verify(inProject, timeout(5_000)).sendMessage(new TextMessage("test"));
        verify(otherUser, timeout(5_000)).sendMessage(new TextMessage("someone-elses"));
        verify(projectless, never()).sendMessage(new TextMessage("project-log"));
        verify(projectless, never()).sendMessage(new TextMessage("assigned"));
        verify(projectless, never()).sendMessage(new TextMessage("someone-elses"));
        assertThat(handler.getActiveConnectionCount()).isEqualTo(3);
    }

    @Test
    void accessChecksNeverCloseASessionWithoutAProject() throws Exception {
        when(memberships.withAccess(anyCollection())).thenReturn(Set.of());
        WebSocketSession projectless = openWithoutProject("settings", 1L);
        handler.afterConnectionEstablished(projectless);

        accessGuard.recheckUser(1L);
        accessGuard.recheckAll();

        verify(projectless, never()).close(any(CloseStatus.class));
        assertThat(handler.getActiveConnectionCount()).isEqualTo(1);
        handler.afterConnectionClosed(projectless, CloseStatus.NORMAL);
        assertThat(handler.getActiveConnectionCount()).isZero();
    }

    @Test
    void projectMessagesReachOnlyTheSessionsOfThatProject() throws Exception {
        WebSocketSession own = open("own", 1L, PROJECT);
        WebSocketSession foreign = open("foreign", 1L, 8L);
        handler.afterConnectionEstablished(own);
        handler.afterConnectionEstablished(foreign);

        handler.sendToProject(PROJECT, "own-log");
        handler.sendToProject(8L, "foreign-log");

        verify(own, timeout(5_000)).sendMessage(new TextMessage("own-log"));
        verify(foreign, timeout(5_000)).sendMessage(new TextMessage("foreign-log"));
        verify(own, never()).sendMessage(new TextMessage("foreign-log"));
        verify(foreign, never()).sendMessage(new TextMessage("own-log"));
    }

    @Test
    void userMessagesStayWithTheUserAndTheProject() throws Exception {
        WebSocketSession target = open("target", 1L, PROJECT);
        WebSocketSession sameUserElsewhere = open("elsewhere", 1L, 8L);
        handler.afterConnectionEstablished(target);
        handler.afterConnectionEstablished(sameUserElsewhere);

        handler.sendToUserInProject(PROJECT, 1L, "assigned");
        handler.sendToUserInProject(PROJECT, 2L, "for someone else");
        handler.sendToUser(1L, "test");

        verify(target, timeout(5_000)).sendMessage(new TextMessage("assigned"));
        verify(target, timeout(5_000)).sendMessage(new TextMessage("test"));
        verify(sameUserElsewhere, timeout(5_000)).sendMessage(new TextMessage("test"));
        verify(sameUserElsewhere, never()).sendMessage(new TextMessage("assigned"));
        verify(target, never()).sendMessage(new TextMessage("for someone else"));
    }

    @Test
    void accessLostBetweenHandshakeAndRegistrationClosesTheSession() throws Exception {
        when(memberships.withAccess(anyCollection())).thenReturn(Set.of());
        WebSocketSession session = open("late", 1L, PROJECT);

        handler.afterConnectionEstablished(session);

        verify(session).close(SessionAccessGuard.ACCESS_LOST);
        assertThat(handler.getActiveConnectionCount()).isZero();
    }

    @Test
    void sessionIsRegisteredBeforeTheSecondCheckSoNoChangeFallsInBetween() throws Exception {
        when(memberships.withAccess(anyCollection())).thenAnswer(inv -> {
            assertThat(sessions.size()).as("registered sessions while access is read").isEqualTo(1);
            return Set.copyOf(inv.<Collection<UserProject>>getArgument(0));
        });

        handler.afterConnectionEstablished(open("ordered", 1L, PROJECT));

        assertThat(handler.getActiveConnectionCount()).isEqualTo(1);
    }

    @Test
    void sessionIsClosedWhenItsAccessCannotBeRead() throws Exception {
        when(memberships.withAccess(anyCollection())).thenThrow(new IllegalStateException("database down"));
        WebSocketSession session = open("unchecked", 1L, PROJECT);

        handler.afterConnectionEstablished(session);

        verify(session).close(CloseStatus.SERVER_ERROR);
        assertThat(handler.getActiveConnectionCount()).isZero();
    }

    @Test
    void recheckClosesOnlyTheSessionsWithoutAccess() throws Exception {
        WebSocketSession kept = open("kept", 1L, PROJECT);
        WebSocketSession lost = open("lost", 1L, 8L);
        handler.afterConnectionEstablished(kept);
        handler.afterConnectionEstablished(lost);
        when(memberships.withAccess(anyCollection())).thenReturn(Set.of(new UserProject(1L, PROJECT)));

        accessGuard.recheckUser(2L);
        verify(lost, never()).close(any(CloseStatus.class));
        accessGuard.recheckUser(1L);

        verify(lost).close(SessionAccessGuard.ACCESS_LOST);
        verify(kept, never()).close(any(CloseStatus.class));
        assertThat(handler.getActiveConnectionCount()).isEqualTo(1);
    }

    @Test
    void aFailedPeriodicCheckDoesNotStopTheNextOne() throws Exception {
        WebSocketSession session = open("later", 1L, PROJECT);
        handler.afterConnectionEstablished(session);
        when(memberships.withAccess(anyCollection())).thenThrow(new IllegalStateException("database down"))
                .thenReturn(Set.of());

        assertThatThrownBy(accessGuard::recheckAll).isInstanceOf(IllegalStateException.class);
        verify(session, never()).close(any(CloseStatus.class));
        accessGuard.recheckAll();

        verify(session).close(SessionAccessGuard.ACCESS_LOST);
    }
}
