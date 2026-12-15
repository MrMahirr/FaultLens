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
 * sends to. User and project come from the handshake and never change for a session.
 *
 * <p>Sessions opened without a project (settings pages) belong to no project: they are only reachable
 * through {@link #ofUser(long)}, so they can never receive a project's logs or alarms.
 */
@Component
class ProjectSessions {
    private final Map<Long, Map<String, WebSocketSession>> byProject = new ConcurrentHashMap<>();
    private final Map<String, WebSocketSession> withoutProject = new ConcurrentHashMap<>();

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

    void add(long projectId, WebSocketSession session) {
        // compute, not computeIfAbsent + put: remove() may drop the project's map in between.
        byProject.compute(projectId, (id, existing) -> {
            Map<String, WebSocketSession> sessions = existing == null ? new ConcurrentHashMap<>() : existing;
            sessions.put(session.getId(), session);
            return sessions;
        });
    }

    /** Registers a session that shows no project; it receives the user's own notifications only. */
    void addWithoutProject(WebSocketSession session) {
        withoutProject.put(session.getId(), session);
    }

    void remove(WebSocketSession session) {
        withoutProject.remove(session.getId());
        ownerOf(session).ifPresent(owner -> byProject.computeIfPresent(owner.projectId(), (id, sessions) -> {
            sessions.remove(session.getId());
            return sessions.isEmpty() ? null : sessions;
        }));
    }

    Collection<WebSocketSession> inProject(long projectId) {
        return byProject.getOrDefault(projectId, Map.of()).values();
    }

    List<WebSocketSession> ofUser(long userId) {
        return all().stream()
                .filter(session -> userOf(session).filter(id -> id == userId).isPresent())
                .toList();
    }

    /** Every session, for housekeeping (heartbeat, access checks, shutdown) and never for sending data. */
    List<WebSocketSession> all() {
        return Stream.concat(byProject.values().stream().flatMap(sessions -> sessions.values().stream()),
                withoutProject.values().stream()).toList();
    }

    int size() {
        return byProject.values().stream().mapToInt(Map::size).sum() + withoutProject.size();
    }
}
