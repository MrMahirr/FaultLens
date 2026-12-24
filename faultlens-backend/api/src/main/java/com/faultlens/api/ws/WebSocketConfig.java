package com.faultlens.api.ws;

import com.faultlens.api.security.JwtService;
import com.faultlens.api.workspace.MembershipService;
import java.util.Arrays;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.HandshakeInterceptor;

@Slf4j
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {
    private final LogWebSocketHandler handler;
    private final JwtService jwtService;
    private final MembershipService memberships;
    private final int maxConnections;
    private final int maxConnectionsPerUser;
    private final String[] allowedOrigins;

    @Autowired
    public WebSocketConfig(
            LogWebSocketHandler handler,
            JwtService jwtService,
            MembershipService memberships,
            @Value("${faultlens.ws.max-connections:1000}") int maxConnections,
            @Value("${faultlens.ws.max-connections-per-user:" + LogWebSocketHandler.DEFAULT_MAX_CONNECTIONS_PER_USER + "}")
            int maxConnectionsPerUser,
            @Value("${faultlens.cors.allowed-origins:http://localhost:3000}") String allowedOrigins) {
        this.handler = handler;
        this.jwtService = jwtService;
        this.memberships = memberships;
        this.maxConnections = maxConnections;
        this.maxConnectionsPerUser = maxConnectionsPerUser;
        this.allowedOrigins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isEmpty())
                .toArray(String[]::new);
    }

    WebSocketConfig(
            LogWebSocketHandler handler,
            JwtService jwtService,
            MembershipService memberships,
            int maxConnections,
            String allowedOrigins) {
        this(handler, jwtService, memberships, maxConnections,
                LogWebSocketHandler.DEFAULT_MAX_CONNECTIONS_PER_USER, allowedOrigins);
    }

    /**
     * Registers the raw WebSocket endpoint.
     *
     * <p>Origins are limited to the same list as REST CORS ({@code CORS_ORIGINS}). Interceptor order
     * matters: unauthenticated clients are rejected before the connection limits are consulted, and
     * the authenticated user id is already in {@code attributes} for the per-user check.
     */
    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ws/logs")
                .setAllowedOrigins(allowedOrigins)
                .addInterceptors(new JwtHandshakeInterceptor(jwtService, memberships), new HandshakeLimitInterceptor());
    }

    /**
     * Handshake interceptor to reject connections early when the global or per-user limit is reached.
     * The authoritative race-free check runs when the session is registered in
     * {@link LogWebSocketHandler#afterConnectionEstablished}.
     */
    class HandshakeLimitInterceptor implements HandshakeInterceptor {
        @Override
        public boolean beforeHandshake(
                ServerHttpRequest request,
                ServerHttpResponse response,
                WebSocketHandler wsHandler,
                Map<String, Object> attributes) throws Exception {

            int activeConnections = handler.getActiveConnectionCount();
            if (maxConnections > 0 && activeConnections >= maxConnections) {
                log.warn("WebSocket handshake rejected. Max connections reached (limit: {}, active: {})",
                        maxConnections, activeConnections);
                response.setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);
                return false;
            }
            if (maxConnectionsPerUser > 0
                    && attributes.get(JwtHandshakeInterceptor.ATTR_USER_ID) instanceof Long userId) {
                int userConnections = handler.getActiveConnectionCountForUser(userId);
                if (userConnections >= maxConnectionsPerUser) {
                    log.warn("WebSocket handshake rejected for user {}. Max connections per user reached (limit: {}, active: {})",
                            userId, maxConnectionsPerUser, userConnections);
                    response.setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
                    return false;
                }
            }
            return true;
        }

        @Override
        public void afterHandshake(
                ServerHttpRequest request,
                ServerHttpResponse response,
                WebSocketHandler wsHandler,
                Exception exception) {
            // No-op
        }
    }
}
