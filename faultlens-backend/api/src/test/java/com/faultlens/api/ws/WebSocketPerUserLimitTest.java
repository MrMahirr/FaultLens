package com.faultlens.api.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.security.JwtService;
import com.faultlens.api.workspace.MembershipService;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.PingMessage;
import org.springframework.web.socket.WebSocketSession;

class WebSocketPerUserLimitTest {
    private ProjectSessions sessions;
    private SessionAccessGuard accessGuard;
    private LogWebSocketHandler handler;
    private WebSocketConfig config;

    @BeforeEach
    void setUp() {
        sessions = new ProjectSessions();
        accessGuard = mock(SessionAccessGuard.class);
        handler = new LogWebSocketHandler(sessions, accessGuard, 1000, 20);
        config = new WebSocketConfig(handler, mock(JwtService.class), mock(MembershipService.class),
                1000, 20, "http://localhost:3000");
    }

    @AfterEach
    void tearDown() {
        handler.destroy();
    }

    @Test
    void twentyFirstConnectionOfOneUserIsRefusedWhileAnotherUserConnectsAndClosingFreesAPlace() throws Exception {
        List<WebSocketSession> userASessions = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            WebSocketSession s = mockSession("a-" + i, 1L, 10L);
            handler.afterConnectionEstablished(s);
            userASessions.add(s);
        }
        assertThat(handler.getActiveConnectionCountForUser(1L)).isEqualTo(20);

        // Handshake interceptor gives early 429 for user 1.
        WebSocketConfig.HandshakeLimitInterceptor interceptor = config.new HandshakeLimitInterceptor();
        MockHttpServletResponse responseA = new MockHttpServletResponse();
        boolean allowedA = interceptor.beforeHandshake(
                new ServletServerHttpRequest(new MockHttpServletRequest("GET", "/ws/logs")),
                new ServletServerHttpResponse(responseA),
                handler,
                Map.of(JwtHandshakeInterceptor.ATTR_USER_ID, 1L));
        assertThat(allowedA).isFalse();
        assertThat(responseA.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());

        // Registration itself also refuses the 21st connection race-free.
        WebSocketSession overflow = mockSession("a-20", 1L, 10L);
        handler.afterConnectionEstablished(overflow);
        verify(overflow).close(CloseStatus.POLICY_VIOLATION.withReason("Max connections per user reached"));
        assertThat(handler.getActiveConnectionCountForUser(1L)).isEqualTo(20);

        // User 2 connects without trouble.
        MockHttpServletResponse responseB = new MockHttpServletResponse();
        assertThat(interceptor.beforeHandshake(
                new ServletServerHttpRequest(new MockHttpServletRequest("GET", "/ws/logs")),
                new ServletServerHttpResponse(responseB),
                handler,
                Map.of(JwtHandshakeInterceptor.ATTR_USER_ID, 2L))).isTrue();
        WebSocketSession userBSession = mockSession("b-0", 2L, 10L);
        handler.afterConnectionEstablished(userBSession);
        assertThat(handler.getActiveConnectionCountForUser(2L)).isEqualTo(1);

        // Closing one of user 1's sessions frees a slot.
        handler.afterConnectionClosed(userASessions.getFirst(), CloseStatus.NORMAL);
        assertThat(handler.getActiveConnectionCountForUser(1L)).isEqualTo(19);
        WebSocketSession replacement = mockSession("a-replacement", 1L, 10L);
        handler.afterConnectionEstablished(replacement);
        assertThat(handler.getActiveConnectionCountForUser(1L)).isEqualTo(20);
    }

    @Test
    void transportErrorAndFailedPingBothFreeTheUsersSlot() throws Exception {
        WebSocketSession s1 = mockSession("err-1", 5L, null);
        WebSocketSession s2 = mockSession("ping-2", 5L, null);
        handler.afterConnectionEstablished(s1);
        handler.afterConnectionEstablished(s2);
        assertThat(handler.getActiveConnectionCountForUser(5L)).isEqualTo(2);

        // Transport error frees s1's slot immediately.
        handler.handleTransportError(s1, new IOException("broken pipe"));
        assertThat(handler.getActiveConnectionCountForUser(5L)).isEqualTo(1);

        // Failed ping in sendHeartbeats frees s2's slot even if close throws.
        doThrow(new IOException("connection reset")).when(s2).sendMessage(any(PingMessage.class));
        doThrow(new IOException("already broken")).when(s2).close(any(CloseStatus.class));
        handler.sendHeartbeats();
        assertThat(handler.getActiveConnectionCountForUser(5L)).isZero();
        assertThat(handler.getActiveConnectionCount()).isZero();
    }

    @Test
    void concurrentRegistrationsNeverExceedPerUserLimit() throws Exception {
        int threads = 40;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger closed = new AtomicInteger();
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                String id = "race-" + i;
                futures.add(pool.submit(() -> {
                    start.await();
                    WebSocketSession s = mockSession(id, 99L, null);
                    org.mockito.Mockito.doAnswer(inv -> {
                        closed.incrementAndGet();
                        return null;
                    }).when(s).close(any(CloseStatus.class));
                    handler.afterConnectionEstablished(s);
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(handler.getActiveConnectionCountForUser(99L)).isEqualTo(20);
        assertThat(handler.getActiveConnectionCount()).isEqualTo(20);
        assertThat(closed.get()).isEqualTo(20);
    }

    private static WebSocketSession mockSession(String id, long userId, Long projectId) {
        WebSocketSession session = mock(WebSocketSession.class);
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(JwtHandshakeInterceptor.ATTR_USER_ID, userId);
        attrs.put(JwtHandshakeInterceptor.ATTR_USERNAME, "user-" + userId);
        if (projectId != null) {
            attrs.put(JwtHandshakeInterceptor.ATTR_PROJECT_ID, projectId);
        }
        attrs.put(JwtHandshakeInterceptor.ATTR_EXPIRES_AT, System.currentTimeMillis() + 60_000L);
        when(session.getId()).thenReturn(id);
        when(session.getAttributes()).thenReturn(attrs);
        when(session.isOpen()).thenReturn(true);
        return session;
    }
}
