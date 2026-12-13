package com.faultlens.api.security;

import com.faultlens.api.workspace.MembershipService;
import com.faultlens.api.workspace.ProjectAccess;
import com.faultlens.common.tenant.TenantIds;
import com.faultlens.common.tenant.TenantScope;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

/**
 * Puts a signed-in user's request into the project named by {@value #HEADER} (P11 / A4), after
 * checking the membership. On these paths the role of the membership <em>replaces</em> the global
 * role of the token: a platform admin is nobody in a workspace they do not belong to.
 *
 * <p>Requests without a user pass: anonymous ones get the usual 401 from the URL rules, API keys
 * carry their own project ({@link ApiKeyAuthFilter}).
 *
 * <p>Not a Spring bean on purpose: Spring Boot would register a filter bean a second time, outside
 * the security chain. {@link SecurityConfig} creates it.
 */
@Slf4j
@RequiredArgsConstructor
public class TenantFilter extends OncePerRequestFilter {
    public static final String HEADER = "X-FaultLens-Project";

    private final MembershipService memberships;
    private final ObjectMapper objectMapper;

    /** Needed on the second half of asynchronous requests too, see {@link ProjectScopedChain}. */
    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (request.getDispatcherType() == DispatcherType.ASYNC) {
            ProjectScopedChain.resume(request, response, chain);
            return;
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof CurrentUser user)
                || !ProjectPaths.requiresProject(request)) {
            chain.doFilter(request, response);
            return;
        }

        if (ProjectPaths.takesApiKeysOnly(request)) {
            // Before the project: asking for a header would suggest that the request could succeed.
            reject(response, HttpServletResponse.SC_FORBIDDEN, "ACCESS_DENIED",
                    "Logs are pushed with an API key, not with a user token");
            return;
        }

        OptionalLong projectId = TenantIds.parse(request.getHeader(HEADER));
        if (projectId.isEmpty()) {
            reject(response, HttpServletResponse.SC_BAD_REQUEST, "PROJECT_REQUIRED",
                    "The " + HEADER + " header must name a project");
            return;
        }

        Optional<ProjectAccess> access;
        try {
            access = memberships.access(user.id(), projectId.getAsLong());
        } catch (DataAccessException ex) {
            // Left to the container this would be dispatched to /error and answered with 401 there,
            // and clients would end a session that is fine.
            log.error("Could not check the project membership of user {}", user.id(), ex);
            reject(response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                    "An unexpected error occurred");
            return;
        }
        if (access.isEmpty()) {
            // The same answer whether or not the project exists, so ids cannot be probed.
            reject(response, HttpServletResponse.SC_NOT_FOUND, "PROJECT_NOT_FOUND", "Project not found");
            return;
        }

        ProjectAccess granted = access.get();
        ProjectScopedChain.proceed(
                new UsernamePasswordAuthenticationToken(user, null,
                        List.of(new SimpleGrantedAuthority("ROLE_" + granted.role()))),
                new TenantScope(granted.workspaceId(), granted.projectId(), false), request, response, chain);
    }

    private void reject(HttpServletResponse response, int status, String code, String message) throws IOException {
        SecurityContextHolder.clearContext();
        SecurityErrors.write(response, objectMapper, status, code, message);
    }
}
