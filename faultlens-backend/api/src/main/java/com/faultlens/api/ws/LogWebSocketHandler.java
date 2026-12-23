package com.faultlens.api.ws;

import com.faultlens.api.workspace.UserProject;
import com.faultlens.api.ws.ProjectSessions.RegisterResult;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.PingMessage;
import org.springframework.web.socket.SubProtocolCapable;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * The live sessions of {@code /ws/logs}. Everything is sent to the sessions of one project or of one
 * user; there is no way to reach all sessions (P11 / 6).
 */
@Slf4j
@Component
public class LogWebSocketHandler extends TextWebSocketHandler implements SubProtocolCapable, DisposableBean {
    /** Application close code sent when the session's JWT has expired (4000-4999 = app-defined). */
    static final CloseStatus TOKEN_EXPIRED = new CloseStatus(4401, "Token expired");
    static final int DEFAULT_MAX_CONNECTIONS_PER_USER = 20;

    private final ProjectSessions sessions;
    private final SessionAccessGuard accessGuard;
    private final int maxConnections;
    private final int maxConnectionsPerUser;
    private final ExecutorService broadcastExecutor;
    private final ScheduledExecutorService heartbeatScheduler;

    @Autowired
    public LogWebSocketHandler(
            ProjectSessions sessions,
            SessionAccessGuard accessGuard,
            @Value("${faultlens.ws.max-connections:1000}") int maxConnections,
            @Value("${faultlens.ws.max-connections-per-user:" + DEFAULT_MAX_CONNECTIONS_PER_USER + "}")
            int maxConnectionsPerUser) {
        this.sessions = sessions;
        this.accessGuard = accessGuard;
        this.maxConnections = maxConnections;
        this.maxConnectionsPerUser = maxConnectionsPerUser;
        
        // Bounded thread pool to prevent OOM
        this.broadcastExecutor = new ThreadPoolExecutor(
                4, // Core pool size
                16, // Max pool size
                60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(5000), // Bounded capacity
                new ThreadPoolExecutor.DiscardOldestPolicy() // Protect from OOM by discarding oldest
        );

        this.heartbeatScheduler = new ScheduledThreadPoolExecutor(1);
        this.heartbeatScheduler.scheduleAtFixedRate(this::sendHeartbeats, 10, 10, TimeUnit.SECONDS);
    }

    LogWebSocketHandler(ProjectSessions sessions, SessionAccessGuard accessGuard, int maxConnections) {
        this(sessions, accessGuard, maxConnections, DEFAULT_MAX_CONNECTIONS_PER_USER);
    }

    /**
     * Accepts the {@code bearer} sub-protocol offered by authenticated clients
     * ({@code ["bearer", token]}); see {@link JwtHandshakeInterceptor}.
     */
    @Override
    public List<String> getSubProtocols() {
        return List.of(JwtHandshakeInterceptor.BEARER_PROTOCOL);
    }

    /**
     * Gets the active connection count.
     */
    public int getActiveConnectionCount() {
        return sessions.size();
    }

    /**
     * Gets the active connection count for a single user on this instance.
     */
    public int getActiveConnectionCountForUser(long userId) {
        return sessions.countOfUser(userId);
    }

    /**
     * Registers a client session under the project checked at the handshake, atomically enforcing
     * both the global and per-user connection limits.
     */
    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        if (ProjectSessions.userOf(session).isEmpty()) {
            log.warn("Rejecting session {} without a user", session.getId());
            session.close(CloseStatus.POLICY_VIOLATION.withReason("User required"));
            return;
        }

        // Decorate session to handle slow consumers and enable concurrent/async writes safely
        WebSocketSession decoratedSession = new ConcurrentWebSocketSessionDecorator(session, 5000, 1024 * 1024);
        RegisterResult registered = sessions.tryRegister(decoratedSession, maxConnections, maxConnectionsPerUser);
        if (registered == RegisterResult.GLOBAL_LIMIT_REACHED) {
            log.warn("Max connection limit reached ({}). Rejecting session {}", maxConnections, session.getId());
            session.close(CloseStatus.POLICY_VIOLATION.withReason("Max connection limit reached"));
            return;
        }
        if (registered == RegisterResult.USER_LIMIT_REACHED) {
            log.warn("Max per-user connection limit reached ({}) for user {}. Rejecting session {}",
                    maxConnectionsPerUser, ProjectSessions.userOf(session).orElse(-1L), session.getId());
            session.close(CloseStatus.POLICY_VIOLATION.withReason("Max connections per user reached"));
            return;
        }

        Optional<UserProject> owner = ProjectSessions.ownerOf(session);
        if (owner.isEmpty()) {
            // No project (settings pages): nothing to check, and only the user's own messages arrive.
            log.info("WebSocket connection established without a project: {}. Active sessions: {}",
                    session.getId(), sessions.size());
            return;
        }
        log.info("WebSocket connection established: {}. Active sessions: {}", session.getId(), sessions.size());
        recheckAccess(decoratedSession);
    }

    /**
     * Asks once more now that the session is registered. A membership change after the handshake
     * check is either visible to this query or announced after the registration, in which case the
     * listener finds the session.
     */
    private void recheckAccess(WebSocketSession session) throws IOException {
        try {
            accessGuard.recheck(List.of(session));
        } catch (RuntimeException ex) {
            log.error("Could not confirm the project access of session {}, closing it", session.getId(), ex);
            sessions.remove(session);
            session.close(CloseStatus.SERVER_ERROR);
        }
    }

    /**
     * Removes a closed client session.
     */
    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessions.remove(session);
        log.info("WebSocket connection closed: {}. Reason: {}. Active sessions: {}", session.getId(), status, sessions.size());
    }

    /**
     * Removes a session that hit a transport error so its slot is always freed even if
     * {@link #afterConnectionClosed} is delayed or never fires.
     */
    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        sessions.remove(session);
        log.warn("WebSocket transport error for session {}: {}", session.getId(), exception.getMessage());
        if (session.isOpen()) {
            try {
                session.close(CloseStatus.SERVER_ERROR);
            } catch (IOException ignored) {
                // Ignore close failure after transport error
            }
        }
    }

    /**
     * Sends a pre-serialized payload to the sessions of one project, asynchronously. Only this
     * instance's sessions, like the other send methods.
     */
    public void sendToProject(long projectId, String payload) {
        send(() -> sessions.inProject(projectId), payload);
    }

    /** Sends a pre-serialized payload to one user's sessions in one project (P10 / 2.2). */
    public void sendToUserInProject(long projectId, long userId, String payload) {
        send(() -> sessions.ofUser(userId).stream().filter(session -> ProjectSessions.ownerOf(session)
                .filter(owner -> owner.projectId() == projectId).isPresent()).toList(), payload);
    }

    /** Sends a pre-serialized payload to one user's sessions, whichever project they show (or none). */
    public void sendToUser(long userId, String payload) {
        send(() -> sessions.ofUser(userId), payload);
    }

    /** The receivers are looked up when the message is sent: a session withdrawn meanwhile gets nothing. */
    private void send(Supplier<Collection<WebSocketSession>> receivers, String payload) {
        if (sessions.size() == 0) {
            return;
        }
        broadcastExecutor.submit(() -> {
            for (WebSocketSession session : receivers.get()) {
                if (!session.isOpen()) {
                    sessions.remove(session);
                    continue;
                }
                try {
                    session.sendMessage(new TextMessage(payload));
                } catch (Exception ex) {
                    log.warn("WebSocket async send failed for session {}: {}", session.getId(), ex.getMessage());
                    if (!session.isOpen()) {
                        sessions.remove(session);
                    }
                }
            }
        });
    }

    /**
     * Periodically pings all sessions to clean up dead connections and closes sessions whose
     * token has expired, so a revoked/expired login cannot keep streaming logs.
     */
    void sendHeartbeats() {
        long now = System.currentTimeMillis();
        for (WebSocketSession session : sessions.all()) {
            if (!session.isOpen()) {
                sessions.remove(session);
                continue;
            }
            if (isExpired(session, now)) {
                log.info("Closing WebSocket session {}: token expired", session.getId());
                sessions.remove(session);
                try {
                    session.close(TOKEN_EXPIRED);
                } catch (IOException ioEx) {
                    // Ignore
                }
                continue;
            }
            try {
                session.sendMessage(new PingMessage(ByteBuffer.wrap(new byte[0])));
            } catch (Exception ex) {
                log.warn("Ping failed for session {}, closing connection: {}", session.getId(), ex.getMessage());
                sessions.remove(session);
                try {
                    session.close(CloseStatus.SESSION_NOT_RELIABLE);
                } catch (IOException ioEx) {
                    // Ignore
                }
            }
        }
    }

    private static boolean isExpired(WebSocketSession session, long now) {
        Object expiresAt = session.getAttributes().get(JwtHandshakeInterceptor.ATTR_EXPIRES_AT);
        return expiresAt instanceof Long expiry && expiry <= now;
    }

    @Override
    public void destroy() {
        log.info("Shutting down WebSocket executors and closing active sessions...");
        heartbeatScheduler.shutdownNow();
        broadcastExecutor.shutdown();
        try {
            if (!broadcastExecutor.awaitTermination(3, TimeUnit.SECONDS)) {
                broadcastExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            broadcastExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        
        for (WebSocketSession session : sessions.all()) {
            sessions.remove(session);
            try {
                session.close(CloseStatus.GOING_AWAY);
            } catch (IOException e) {
                // Ignore
            }
        }
    }
}

