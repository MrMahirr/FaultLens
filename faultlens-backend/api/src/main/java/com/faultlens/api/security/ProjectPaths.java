package com.faultlens.api.security;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.server.PathContainer;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Which paths work on a project (P11 / A4), and which of those take API keys only. Everything does unless it is listed here, so an endpoint
 * added later is checked against the memberships until someone decides otherwise.
 *
 * <p>Requests are matched with Spring Security's own matcher, which reads a path exactly as Spring
 * MVC does when it picks the controller: an encoded or otherwise unusual spelling cannot count as
 * one kind of path here and reach a controller of the other kind.
 */
public final class ProjectPaths {
    private static final List<String> WITHOUT_PROJECT = List.of(
            // The caller's own account, their workspaces and invitations
            "/api/v1/auth/**", "/api/v1/account/**", "/api/v1/workspaces/**", "/api/v1/projects/**",
            "/api/v1/invitations/**",
            // The platform: decided by the global role, never by a role in some workspace
            "/api/v1/platform/**", "/api/v1/settings/**",
            "/actuator/**", "/livez", "/readyz",
            "/v3/api-docs/**", "/v3/api-docs.yaml", "/swagger-ui/**", "/swagger-ui.html",
            // Handshakes name their project in the query (JwtHandshakeInterceptor)
            "/ws/**");

    private static final List<PathPatternRequestMatcher> REQUEST_MATCHERS = WITHOUT_PROJECT.stream()
            .map(PathPatternRequestMatcher::pathPattern).toList();
    private static final List<PathPatternRequestMatcher> API_KEY_MATCHERS = ApiKeyScope.LOGS_INGEST.pathPatterns()
            .stream().map(PathPatternRequestMatcher::pathPattern).toList();
    private static final List<PathPattern> PATH_PATTERNS = WITHOUT_PROJECT.stream()
            .map(PathPatternParser.defaultInstance::parse).toList();

    private ProjectPaths() {
    }

    static boolean requiresProject(HttpServletRequest request) {
        return REQUEST_MATCHERS.stream().noneMatch(matcher -> matcher.matches(request));
    }

    /** Ingest: the key names the source and the project, so a user has nothing to do there. */
    static boolean takesApiKeysOnly(HttpServletRequest request) {
        return API_KEY_MATCHERS.stream().anyMatch(matcher -> matcher.matches(request));
    }

    /** The same rule for a path of the OpenAPI document, e.g. {@code /api/v1/logs/{id}}. */
    public static boolean requiresProject(String path) {
        PathContainer container = PathContainer.parsePath(path);
        return PATH_PATTERNS.stream().noneMatch(pattern -> pattern.matches(container));
    }
}
