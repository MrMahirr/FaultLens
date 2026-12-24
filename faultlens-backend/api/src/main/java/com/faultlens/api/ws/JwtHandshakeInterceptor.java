package com.faultlens.api.ws;

import com.faultlens.api.security.JwtService;
import com.faultlens.api.workspace.MembershipService;
import com.faultlens.common.tenant.TenantIds;
import io.jsonwebtoken.Claims;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Authenticates WebSocket handshakes with a JWT and checks the user's access to the project in
 * {@code ?project={id}}; the session belongs to that project for its whole life. A handshake without
 * any query is a project-less session: it receives only messages addressed to the user, never a
 * project's logs or alarms.
 *
 * <p>Browsers cannot set an {@code Authorization} header on a WebSocket request, so the client
 * sends the token as a sub-protocol: {@code new WebSocket(url, ["bearer", token])}. This keeps
 * the token out of URLs (and therefore out of proxy/access logs). The server answers with the
 * {@code bearer} sub-protocol, see {@link LogWebSocketHandler#getSubProtocols()}.
 */
@Slf4j
public class JwtHandshakeInterceptor implements HandshakeInterceptor {
    /** Sub-protocol name that marks the following entry as a bearer token. */
    public static final String BEARER_PROTOCOL = "bearer";
    /** Session attribute holding the authenticated username. */
    public static final String ATTR_USERNAME = "faultlens.username";
    /** Session attribute holding the stable authenticated user id. */
    public static final String ATTR_USER_ID = "faultlens.userId";
    /** Session attribute holding the id of the project the session shows. */
    public static final String ATTR_PROJECT_ID = "faultlens.projectId";
    /** Query parameter naming the project; browsers cannot send a header with a handshake. */
    static final String PROJECT_PARAMETER = "project";
    /** Session attribute holding the token expiry in epoch milliseconds. */
    public static final String ATTR_EXPIRES_AT = "faultlens.expiresAt";

    private final JwtService jwtService;
    private final MembershipService memberships;

    public JwtHandshakeInterceptor(JwtService jwtService, MembershipService memberships) {
        this.jwtService = jwtService;
        this.memberships = memberships;
    }

    @Override
    public boolean beforeHandshake(
            ServerHttpRequest request,
            ServerHttpResponse response,
            WebSocketHandler wsHandler,
            Map<String, Object> attributes) {
        Optional<String> token = extractToken(request);
        if (token.isEmpty() || !jwtService.validateToken(token.get())) {
            log.debug("WebSocket handshake rejected from {}: missing or invalid token", request.getRemoteAddress());
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }

        Claims claims = jwtService.parse(token.get());
        var currentUser = JwtService.currentUser(claims);
        if (currentUser.isEmpty()) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        if (JwtService.requiresPasswordChange(claims)) {
            log.debug("WebSocket handshake rejected for {}: password change required", claims.getSubject());
            response.setStatusCode(HttpStatus.FORBIDDEN);
            return false;
        }
        if (hasQuery(request)) {
            OptionalLong projectId = requestedProject(request);
            if (projectId.isEmpty()) {
                response.setStatusCode(HttpStatus.BAD_REQUEST);
                return false;
            }
            if (memberships.access(currentUser.get().id(), projectId.getAsLong()).isEmpty()) {
                log.debug("WebSocket handshake rejected for {}: no access to the project", claims.getSubject());
                response.setStatusCode(HttpStatus.FORBIDDEN);
                return false;
            }
            attributes.put(ATTR_PROJECT_ID, projectId.getAsLong());
        }
        attributes.put(ATTR_USER_ID, currentUser.get().id());
        attributes.put(ATTR_USERNAME, currentUser.get().username());
        if (claims.getExpiration() != null) {
            attributes.put(ATTR_EXPIRES_AT, claims.getExpiration().getTime());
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

    /** Without any query the session shows no project (settings pages) and gets only the user's own messages. */
    private static boolean hasQuery(ServerHttpRequest request) {
        String query = request.getURI().getRawQuery();
        return query != null && !query.isEmpty();
    }

    /** The project to show; empty unless the query names exactly one valid id. */
    private static OptionalLong requestedProject(ServerHttpRequest request) {
        List<String> values = UriComponentsBuilder.fromUri(request.getURI()).build()
                .getQueryParams().get(PROJECT_PARAMETER);
        return values == null || values.size() != 1 ? OptionalLong.empty() : TenantIds.parse(values.getFirst());
    }

    /**
     * Returns the entry that follows {@code bearer} in the {@code Sec-WebSocket-Protocol} header.
     */
    static Optional<String> extractToken(ServerHttpRequest request) {
        List<String> protocols = request.getHeaders().getOrEmpty(WebSocketHttpHeaders.SEC_WEBSOCKET_PROTOCOL).stream()
                .flatMap(value -> Arrays.stream(value.split(",")))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .toList();

        int bearerIndex = protocols.indexOf(BEARER_PROTOCOL);
        if (bearerIndex < 0 || bearerIndex + 1 >= protocols.size()) {
            return Optional.empty();
        }
        return Optional.of(protocols.get(bearerIndex + 1));
    }
}
