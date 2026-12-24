package com.faultlens.api.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.faultlens.api.security.JwtService;
import com.faultlens.api.workspace.MembershipService;
import com.faultlens.api.workspace.ProjectAccess;
import com.faultlens.api.workspace.UserProject;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * Real handshakes against an embedded Tomcat with only the WebSocket slice loaded
 * (no database, Kafka or Redis), covering token, sub-protocol negotiation and origin checks.
 */
@SpringBootTest(
        classes = WebSocketHandshakeTest.WebSocketSlice.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "faultlens.jwt.secret=faultlens-test-secret-needs-at-least-256-bits-value",
                "faultlens.jwt.expiration-ms=60000",
                "faultlens.cors.allowed-origins=http://localhost:3000",
                "faultlens.ws.max-connections=10"
        })
class WebSocketHandshakeTest {
    private static final String ALLOWED_ORIGIN = "http://localhost:3000";

    @LocalServerPort
    private int port;

    @Autowired
    private JwtService jwtService;

    @Test
    void connectsWithValidTokenAndNegotiatesBearerProtocol() throws Exception {
        String token = jwtService.generateToken(1L, "admin", List.of("ADMIN"));

        WebSocketSession session = connect(ALLOWED_ORIGIN, "bearer", token);
        try {
            assertThat(session.isOpen()).isTrue();
            assertThat(session.getAcceptedProtocol()).isEqualTo("bearer");
        } finally {
            session.close();
        }
    }

    @Test
    void connectsWithoutAProjectForTheUsersOwnNotifications() throws Exception {
        String token = jwtService.generateToken(1L, "admin", List.of("ADMIN"));

        WebSocketSession session = connectTo(ALLOWED_ORIGIN, "", "bearer", token);
        try {
            assertThat(session.isOpen()).isTrue();
        } finally {
            session.close();
        }
    }

    @Test
    void rejectsHandshakeWithoutToken() {
        assertThatThrownBy(() -> connect(ALLOWED_ORIGIN)).isInstanceOf(ExecutionException.class);
    }

    @Test
    void rejectsHandshakeWithInvalidToken() {
        assertThatThrownBy(() -> connect(ALLOWED_ORIGIN, "bearer", "not-a-jwt"))
                .isInstanceOf(ExecutionException.class);
    }

    @Test
    void rejectsHandshakeFromDisallowedOrigin() {
        String token = jwtService.generateToken(1L, "admin", List.of("ADMIN"));

        assertThatThrownBy(() -> connect("https://evil.example", "bearer", token))
                .isInstanceOf(ExecutionException.class);
    }

    private WebSocketSession connect(String origin, String... protocols) throws Exception {
        return connectTo(origin, "?project=7", protocols);
    }

    private WebSocketSession connectTo(String origin, String query, String... protocols) throws Exception {
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.setOrigin(origin);
        if (protocols.length > 0) {
            headers.setSecWebSocketProtocol(List.of(protocols));
        }
        return new StandardWebSocketClient()
                .execute(new TextWebSocketHandler(), headers, URI.create("ws://localhost:" + port + "/ws/logs" + query))
                .get(5, TimeUnit.SECONDS);
    }

    @SpringBootConfiguration
    @ImportAutoConfiguration({
            // Boot 4: Tomcat's WebSocket support is part of its servlet web server auto-configuration.
            TomcatServletWebServerAutoConfiguration.class,
            DispatcherServletAutoConfiguration.class
    })
    @Import({WebSocketConfig.class, LogWebSocketHandler.class, ProjectSessions.class, SessionAccessGuard.class,
            JwtService.class})
    static class WebSocketSlice {
        /** The admin (id 1) of these tests is a member of project 7. */
        @Bean
        MembershipService membershipService() {
            MembershipService memberships = mock(MembershipService.class);
            when(memberships.access(1L, 7L)).thenReturn(Optional.of(new ProjectAccess(3L, 7L, "ADMIN")));
            when(memberships.withAccess(anyCollection())).thenReturn(Set.of(new UserProject(1L, 7L)));
            return memberships;
        }
    }
}
