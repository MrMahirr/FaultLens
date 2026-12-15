package com.faultlens.api.ws;

import com.faultlens.api.workspace.MembershipService;
import com.faultlens.api.workspace.UserProject;
import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

/**
 * Ends live sessions whose user lost access to the project (P11 / 6). The handshake checks access
 * only once, while a session stays open for as long as its token is valid.
 *
 * <p>Sessions are checked again when the user's memberships change ({@code membership-changed} on
 * Redis) and, because Redis pub/sub may lose a message, all of them every
 * {@code faultlens.ws.access-recheck-ms} (5 seconds). A removed member is therefore out within
 * about 5 seconds even when the message is lost, provided the database can be read.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SessionAccessGuard {
    /** Application close code: the user may no longer see this project. */
    static final CloseStatus ACCESS_LOST = new CloseStatus(4403, "Project access lost");

    private final ProjectSessions sessions;
    private final MembershipService memberships;
    private final AtomicBoolean checkingAll = new AtomicBoolean();

    /** Closes the user's sessions in projects they can no longer use. */
    public void recheckUser(long userId) {
        recheck(sessions.ofUser(userId));
    }

    /**
     * The same for all sessions, with one query. At a fixed rate: Spring then gives every run its
     * own thread, so neither a slow database here nor another job can hold the other up.
     */
    @Scheduled(fixedRateString = "${faultlens.ws.access-recheck-ms:5000}")
    void recheckAll() {
        if (!checkingAll.compareAndSet(false, true)) {
            return; // the previous run still waits for the database
        }
        List<WebSocketSession> revoked;
        try {
            revoked = withdraw(sessions.all());
        } finally {
            checkingAll.set(false);
        }
        revoked.forEach(SessionAccessGuard::close);
    }

    /** Checks registered sessions and closes those without access. */
    void recheck(Collection<WebSocketSession> candidates) {
        withdraw(candidates).forEach(SessionAccessGuard::close);
    }

    /**
     * Unregisters the sessions without access and returns them. All of them before the first is
     * closed: closing can wait for a slow client, and none may receive anything meanwhile.
     */
    private List<WebSocketSession> withdraw(Collection<WebSocketSession> candidates) {
        // Sessions without a project have no project access to lose.
        List<WebSocketSession> inProjects = candidates.stream()
                .filter(session -> ProjectSessions.ownerOf(session).isPresent()).toList();
        Set<UserProject> owners = inProjects.stream().map(ProjectSessions::ownerOf)
                .flatMap(Optional::stream).collect(Collectors.toSet());
        Set<UserProject> allowed = memberships.withAccess(owners);
        List<WebSocketSession> revoked = inProjects.stream()
                .filter(session -> ProjectSessions.ownerOf(session).filter(allowed::contains).isEmpty())
                .toList();
        revoked.forEach(sessions::remove);
        return revoked;
    }

    private static void close(WebSocketSession session) {
        log.info("Closing WebSocket session {}: no access to its project any more", session.getId());
        try {
            session.close(ACCESS_LOST);
        } catch (IOException ex) {
            log.debug("WebSocket session {} was already gone", session.getId(), ex);
        }
    }
}
