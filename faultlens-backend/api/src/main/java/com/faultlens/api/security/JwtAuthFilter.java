package com.faultlens.api.security;

import tools.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Slf4j
@Component
public class JwtAuthFilter extends OncePerRequestFilter {
    /** Endpoints a user with a pending password change may still call ("METHOD path"). */
    static final Set<String> PASSWORD_CHANGE_ALLOWED = Set.of(
            "PUT /api/v1/auth/password",
            "GET /api/v1/auth/profile",
            "POST /api/v1/auth/refresh",
            "POST /api/v1/auth/logout");

    private final JwtService jwtService;
    private final ObjectMapper objectMapper;

    public JwtAuthFilter(JwtService jwtService, ObjectMapper objectMapper) {
        this.jwtService = jwtService;
        this.objectMapper = objectMapper;
    }

    /**
     * Authenticates requests that contain a valid bearer token.
     */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (SecurityContextHolder.getContext().getAuthentication() != null) {
            // Sent with an API key as well: the key decides. Taking the user instead would let a
            // request that was checked against the key's scopes and project leave both.
            filterChain.doFilter(request, response);
            return;
        }
        String header = request.getHeader("Authorization");
        // API keys (flk_…) are handled by ApiKeyAuthFilter.
        if (header != null && header.startsWith("Bearer ") && !ApiKeyTokens.looksLikeKey(header.substring(7))) {
            try {
                String token = header.substring(7);
                if (!jwtService.validateToken(token)) {
                    filterChain.doFilter(request, response);
                    return;
                }
                Claims claims = jwtService.parse(token);
                CurrentUser currentUser = JwtService.currentUser(claims).orElse(null);
                if (currentUser == null) {
                    SecurityContextHolder.clearContext();
                    filterChain.doFilter(request, response);
                    return;
                }
                if (JwtService.requiresPasswordChange(claims) && !isAllowedDuringPasswordChange(request)) {
                    SecurityErrors.write(response, objectMapper, HttpServletResponse.SC_FORBIDDEN,
                            "PASSWORD_CHANGE_REQUIRED", "Password must be changed before using the API");
                    return;
                }
                Object rawRoles = claims.get("roles");
                List<SimpleGrantedAuthority> authorities = rawRoles instanceof List<?> roles
                        ? withPlatformAdmin(roles.stream()
                                .map(String::valueOf)
                                .map(role -> role.startsWith("ROLE_") ? role : "ROLE_" + role)
                                .toList())
                        : List.of();
                SecurityContextHolder.getContext().setAuthentication(
                        new UsernamePasswordAuthenticationToken(currentUser, null, authorities));
            } catch (Exception ignored) {
                log.debug("JWT authentication failed");
                SecurityContextHolder.clearContext();
            }
        }
        filterChain.doFilter(request, response);
    }

    /** The global ADMIN role is what makes an account an administrator of the platform. */
    private static List<SimpleGrantedAuthority> withPlatformAdmin(List<String> roles) {
        Stream<String> all = roles.contains("ROLE_" + Roles.ADMIN)
                ? Stream.concat(roles.stream(), Stream.of("ROLE_" + Roles.PLATFORM_ADMIN))
                : roles.stream();
        return all.distinct().map(SimpleGrantedAuthority::new).toList();
    }

    private static boolean isAllowedDuringPasswordChange(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return PASSWORD_CHANGE_ALLOWED.contains(request.getMethod() + " " + path);
    }
}
