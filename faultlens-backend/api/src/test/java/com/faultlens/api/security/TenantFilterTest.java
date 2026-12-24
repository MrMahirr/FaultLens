package com.faultlens.api.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.faultlens.api.workspace.MembershipService;
import com.faultlens.api.workspace.ProjectAccess;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.ObjectMapper;

class TenantFilterTest {
    private static final CurrentUser USER = new CurrentUser(42L, "ayse");

    private final MembershipService memberships = mock(MembershipService.class);
    private final TenantFilter filter = new TenantFilter(memberships, new ObjectMapper());

    @BeforeEach
    void signInAsGlobalAdmin() {
        signIn(USER);
        when(memberships.access(42L, 8L)).thenReturn(Optional.of(new ProjectAccess(3L, 8L, Roles.VIEWER)));
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private static void signIn(Object principal) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                principal, null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
    }

    private static MockHttpServletRequest request(String path, String project) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        if (project != null) {
            request.addHeader(TenantFilter.HEADER, project);
        }
        return request;
    }

    @Test
    void runsTheChainInTheProjectWithTheMembershipsRoleOnly() throws Exception {
        AtomicReference<TenantScope> scope = new AtomicReference<>();
        AtomicReference<List<String>> authorities = new AtomicReference<>();

        filter.doFilter(request("/api/v1/logs", "8"), new MockHttpServletResponse(), (req, res) -> {
            scope.set(TenantContext.current());
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            assertThat(authentication.getPrincipal()).isEqualTo(USER);
            authorities.set(authentication.getAuthorities().stream().map(a -> a.getAuthority()).toList());
        });

        assertThat(scope.get()).isEqualTo(new TenantScope(3L, 8L, false));
        assertThat(authorities.get()).containsExactly("ROLE_VIEWER");
        assertThat(TenantContext.current()).as("scope after the request").isNull();
    }

    @Test
    void theScopeIsGoneAndTheExceptionKeepsItsTypeWhenTheChainFails() {
        for (Exception failure : List.of(new IOException("client went away"), new ServletException("broken"),
                new IllegalStateException("bug"))) {
            signIn(USER);
            FilterChain failing = (req, res) -> {
                assertThat(TenantContext.current()).isNotNull();
                if (failure instanceof IOException io) {
                    throw io;
                }
                if (failure instanceof ServletException servlet) {
                    throw servlet;
                }
                throw (RuntimeException) failure;
            };

            assertThatThrownBy(() -> filter.doFilter(
                    request("/api/v1/logs", "8"), new MockHttpServletResponse(), failing)).isSameAs(failure);
            assertThat(TenantContext.current()).as("scope after %s", failure).isNull();
        }
    }

    @Test
    void pathsWithoutAProjectKeepTheTokensRoleAndIgnoreTheHeader() throws Exception {
        for (String path : new String[] {"/api/v1/platform/users", "/api/v1/platform/users/3/role", "/api/v1/settings/language",
                "/api/v1/projects/3", "/api/v1/workspaces/4/projects",
                "/api/v1/auth/profile", "/api/v1/workspaces", "/api/v1/invitations/x", "/api/v1/account",
                "/api/v1/platform/quotas", "/actuator/metrics", "/v3/api-docs", "/swagger-ui/index.html", "/ws/logs"}) {
            AtomicReference<TenantScope> scope = new AtomicReference<>();
            MockFilterChain chain = new MockFilterChain();

            filter.doFilter(request(path, "8"), new MockHttpServletResponse(), (req, res) -> {
                scope.set(TenantContext.current());
                chain.doFilter(req, res);
            });

            assertThat(chain.getRequest()).as(path).isNotNull();
            assertThat(scope.get()).as(path).isNull();
            assertThat(SecurityContextHolder.getContext().getAuthentication().getAuthorities())
                    .as(path).extracting(Object::toString).containsExactly("ROLE_ADMIN");
        }
        verifyNoInteractions(memberships);
    }

    @Test
    void similarAndUnknownPathsNeedAProject() throws Exception {
        for (String path : new String[] {"/api/v1/usersettings", "/api/v1/user", "/api/v2/users", "/API/V1/users", "/api/v1/users",
                "/api/v1/projectsx",
                "/api/v1/something-new", "/v1/log", "/"}) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();
            signIn(USER);

            filter.doFilter(request(path, null), response, chain);

            assertThat(chain.getRequest()).as(path).isNull();
            assertThat(response.getStatus()).as(path).isEqualTo(400);
        }
    }

    @Test
    void usersNeverReachTheIngestPaths() throws Exception {
        for (String path : new String[] {"/api/v1/ingest/logs", "/api/v1/ingest", "/api/v1/%69ngest/logs", "/v1/logs"}) {
            for (String project : new String[] {null, "8"}) {
                MockHttpServletResponse response = new MockHttpServletResponse();
                MockFilterChain chain = new MockFilterChain();
                signIn(USER);

                filter.doFilter(request(path, project), response, chain);

                assertThat(chain.getRequest()).as(path).isNull();
                assertThat(response.getStatus()).as(path).isEqualTo(403);
                assertThat(response.getContentAsString()).contains("ACCESS_DENIED");
            }
        }
        verifyNoInteractions(memberships);
    }

    @Test
    void callersWithoutAUserIdentityPassUntouched() throws Exception {
        for (Object principal : new Object[] {null, "api-key:ci"}) {
            SecurityContextHolder.clearContext();
            if (principal != null) {
                signIn(principal);
            }
            MockFilterChain chain = new MockFilterChain();

            filter.doFilter(request("/api/v1/logs", "8"), new MockHttpServletResponse(), chain);

            assertThat(chain.getRequest()).as("principal %s", principal).isNotNull();
        }
        verifyNoInteractions(memberships);
    }

    @Test
    void anUnreadableMembershipIsAServerErrorAndNotASignOut() throws Exception {
        when(memberships.access(anyLong(), anyLong())).thenThrow(new DataAccessResourceFailureException("down"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request("/api/v1/logs", "8"), response, chain);

        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(response.getContentAsString()).contains("INTERNAL_ERROR").doesNotContain("down");
    }
}
