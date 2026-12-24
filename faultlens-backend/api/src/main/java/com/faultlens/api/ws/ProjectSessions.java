package com.faultlens.api.ws;

import com.faultlens.api.workspace.UserProject;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;

/**
 * This instance's open live sessions, kept by project so that a sender has to name the project it
 * sends to, and by user so per-user connection limits are enforced race-free (P11 / 23). User and
 * project come from the handshake and never change for a session.
 *
 * <p>Sessions opened without a project (settings pages) belong to no project: they are only reachable
 * through {@link #ofUser(long)}, so they can never receive a project's logs or alarms.
 */
@Component
class ProjectSessions {
    enum RegisterResult {
        REGISTERED,
        GLOBAL_LIMIT_REACHED,
        USER_LIMIT_REACHED
    }

    private final Map<Long, Map<String, WebSocketSession>> byProject = new ConcurrentHashMap<>();
    private final Map<String, WebSocketSession> withoutProject = new ConcurrentHashMap<>();
    private final Map<Long, Map<String, WebSocketSession>> byUser = new ConcurrentHashMap<>();
    private final Object registrationLock = new Object();
    private volatile int totalCount;

    /** The user a session was opened for; empty without a completed handshake. */
    static Optional<Long> userOf(WebSocketSession session) {
        return session.getAttributes().get(JwtHandshakeInterceptor.ATTR_USER_ID) instanceof Long userId
                ? Optional.of(userId) : Optional.empty();
    }

    /** The user and project a session was opened for; empty without a completed handshake check. */
    static Optional<UserProject> ownerOf(WebSocketSession session) {
        Map<String, Object> attributes = session.getAttributes();
        return attributes.get(JwtHandshakeInterceptor.ATTR_USER_ID) instanceof Long userId
                && attributes.get(JwtHandshakeInterceptor.ATTR_PROJECT_ID) instanceof Long projectId
                ? Optional.of(new UserProject(userId, projectId)) : Optional.empty();
    }

    /**
     * Atomically checks both the global instance limit and the per-user limit and registers the
     * session if both allow it. A non-positive limit disables that cap.
     */
    RegisterResult tryRegister(WebSocketSession session, int maxConnections, int maxConnectionsPerUser) {
        long userId = userOf(session)
                .orElseThrow(() -> new IllegalArgumentException("Session has no authenticated userId"));
        Optional<UserProject> owner = ownerOf(session);
        synchronized (registrationLock) {
            if (maxConnections > 0 && totalCount >= maxConnections) {
                return RegisterResult.GLOBAL_LIMIT_REACHED;
            }
            Map<String, WebSocketSession> userSessions = byUser.get(userId);
            if (maxConnectionsPerUser > 0 && userSessions != null && userSessions.size() >= maxConnectionsPerUser) {
                return RegisterResult.USER_LIMIT_REACHED;
            }
            String sessionId = session.getId();
            boolean added = byUser.computeIfAbsent(userId, id -> new ConcurrentHashMap<>())
                    .put(sessionId, session) == null;
            if (owner.isPresent()) {
                byProject.computeIfAbsent(owner.get().projectId(), id -> new ConcurrentHashMap<>())
                        .put(sessionId, session);
            } else {
                withoutProject.put(sessionId, session);
            }
            if (added) {
                totalCount++;
            }
            return RegisterResult.REGISTERED;
        }
    }

    void add(long projectId, WebSocketSession session) {
        synchronized (registrationLock) {
            String sessionId = session.getId();
            boolean added = byProject.computeIfAbsent(projectId, id -> new ConcurrentHashMap<>())
                    .put(sessionId, session) == null;
            userOf(session).ifPresent(userId ->
                    byUser.computeIfAbsent(userId, id -> new ConcurrentHashMap<>()).put(sessionId, session));
            if (added) {
                totalCount++;
            }
        }
    }

    /** Registers a session that shows no project; it receives the user's own notifications only. */
    void addWithoutProject(WebSocketSession session) {
        synchronized (registrationLock) {
            String sessionId = session.getId();
            boolean added = withoutProject.put(sessionId, session) == null;
            userOf(session).ifPresent(userId ->
                    byUser.computeIfAbsent(userId, id -> new ConcurrentHashMap<>()).put(sessionId, session));
            if (added) {
                totalCount++;
            }
        }
    }

    void remove(WebSocketSession session) {
        if (session == null) {
            return;
        }
        String sessionId = session.getId();
        synchronized (registrationLock) {
            boolean removed = withoutProject.remove(sessionId) != null;
            Optional<UserProject> owner = ownerOf(session);
            if (owner.isPresent()) {
                Map<String, WebSocketSession> projectSessions = byProject.get(owner.get().projectId());
                if (projectSessions != null) {
                    if (projectSessions.remove(sessionId) != null) {
                        removed = true;
                    }
                    if (projectSessions.isEmpty()) {
                        byProject.remove(owner.get().projectId());
                    }
                }
            }
            Optional<Long> userId = userOf(session);
            if (userId.isPresent()) {
                Map<String, WebSocketSession> userSessions = byUser.get(userId.get());
                if (userSessions != null) {
                    if (userSessions.remove(sessionId) != null) {
                        removed = true;
                    }
                    if (userSessions.isEmpty()) {
                        byUser.remove(userId.get());
                    }
                }
            }
            if (removed) {
                totalCount = Math.max(0, totalCount - 1);
            }
        }
    }

    Collection<WebSocketSession> inProject(long projectId) {
        Map<String, WebSocketSession> sessions = byProject.get(projectId);
        return sessions == null ? List.of() : List.copyOf(sessions.values());
    }

    List<WebSocketSession> ofUser(long userId) {
        Map<String, WebSocketSession> sessions = byUser.get(userId);
        return sessions == null ? List.of() : List.copyOf(sessions.values());
    }

    int countOfUser(long userId) {
        Map<String, WebSocketSession> sessions = byUser.get(userId);
        return sessions == null ? 0 : sessions.size();
    }

    /** Every session, for housekeeping (heartbeat, access checks, shutdown) and never for sending data. */
    List<WebSocketSession> all() {
        return Stream.concat(byProject.values().stream().flatMap(sessions -> sessions.values().stream()),
                withoutProject.values().stream()).toList();
    }

    int size() {
        return totalCount;
    }
}
