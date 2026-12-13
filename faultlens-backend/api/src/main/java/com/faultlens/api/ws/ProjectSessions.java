package com.faultlens.api.ws;

import com.faultlens.api.workspace.UserProject;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;

/**
 * This instance's open live sessions, kept by project so that a sender has to name the project it
 * sends to. User and project come from the handshake and never change for a session.
 */
@Component
class ProjectSessions {
    private final Map<Long, Map<String, WebSocketSession>> byProject = new ConcurrentHashMap<>();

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

    void remove(WebSocketSession session) {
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
                .filter(session -> ownerOf(session).filter(owner -> owner.userId() == userId).isPresent())
                .toList();
    }

    /** Every session, for housekeeping (heartbeat, access checks, shutdown) and never for sending data. */
    List<WebSocketSession> all() {
        return byProject.values().stream().flatMap(sessions -> sessions.values().stream()).toList();
    }

    int size() {
        return byProject.values().stream().mapToInt(Map::size).sum();
    }
}
