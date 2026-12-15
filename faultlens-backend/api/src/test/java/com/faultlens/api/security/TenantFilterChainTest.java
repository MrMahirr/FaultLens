package com.faultlens.api.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.service.ApiKeyService;
import com.faultlens.api.workspace.MembershipService;
import com.faultlens.api.workspace.ProjectAccess;
import com.faultlens.common.tenant.TenantContext;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * The real filter chain in a real servlet container, with the two things a mocked request cannot
 * show: asynchronous requests, which the container dispatches twice, and how often a filter runs.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        classes = TenantFilterChainTest.TestApp.class,
        properties = {"faultlens.jwt.secret=faultlens-test-secret-needs-at-least-256-bits-value",
                "faultlens.jwt.expiration-ms=60000", "spring.main.web-application-type=servlet"})
class TenantFilterChainTest {
    @LocalServerPort
    private int port;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private MembershipService memberships;

    @Test
    void anAsynchronousRequestIsFinishedAsTheSameCallerInTheProject() throws Exception {
        HttpResponse<String> response = get("/async", "8");

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("async, written as 8 [ROLE_VIEWER]");
    }

    @Test
    void theMembershipIsReadOncePerRequest() throws Exception {
        clearInvocations(memberships);

        assertThat(get("/sync", "8").body()).isEqualTo("8 [ROLE_VIEWER]");

        verify(memberships, times(1)).access(anyLong(), anyLong());
    }

    @Test
    void methodSecuritySeesTheProjectRoleOnly() throws Exception {
        // The token says ADMIN.
        assertThat(get("/admin-only", "8").statusCode()).isEqualTo(403);
    }

    @Test
    void theNextRequestOnTheSameThreadStartsWithoutAProject() throws Exception {
        for (int i = 0; i < 5; i++) {
            assertThat(get("/sync", "8").body()).startsWith("8 ");
            assertThat(get("/failing", "8").statusCode()).isGreaterThanOrEqualTo(400);
            assertThat(get("/api/v1/auth/scope", null).body()).isEqualTo("none [ROLE_ADMIN, ROLE_PLATFORM_ADMIN]");
        }
    }

    private HttpResponse<String> get(String path, String project) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + jwtService.generateToken(42L, "ayse", List.of("ADMIN")));
        if (project != null) {
            request.header(TenantFilter.HEADER, project);
        }
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration({JacksonAutoConfiguration.class, TomcatServletWebServerAutoConfiguration.class,
            DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class,
            ServletWebSecurityAutoConfiguration.class, SecurityFilterAutoConfiguration.class,
            PropertyPlaceholderAutoConfiguration.class})
    @Import({SecurityConfig.class, JwtAuthFilter.class, ApiKeyAuthFilter.class, JwtService.class, Endpoints.class,
            AsyncBodies.class})
    static class TestApp {
        @Bean
        ApiKeyService apiKeyService() {
            return mock(ApiKeyService.class);
        }

        @Bean
        ApiKeyRateLimiter apiKeyRateLimiter() {
            return mock(ApiKeyRateLimiter.class);
        }

        @Bean
        MembershipService membershipService() {
            MembershipService memberships = mock(MembershipService.class);
            when(memberships.access(42L, 8L)).thenReturn(Optional.of(new ProjectAccess(3L, 8L, Roles.VIEWER)));
            return memberships;
        }
    }

    @RestController
    static class Endpoints {
        @GetMapping({"/sync", "/api/v1/auth/scope"})
        String sync() {
            return seen();
        }

        @GetMapping("/async")
        Callable<String> async() {
            return () -> "async";
        }

        @GetMapping("/failing")
        String failing() throws IOException {
            throw new IOException("client went away");
        }

        @GetMapping("/admin-only")
        @PreAuthorize(Roles.ADMIN_ONLY)
        String adminOnly() {
            return seen();
        }

        private static String seen() {
            var scope = TenantContext.current();
            return (scope == null ? "none" : scope.projectId()) + " "
                    + SecurityContextHolder.getContext().getAuthentication().getAuthorities();
        }
    }

    /** Runs when the body is written, for an asynchronous request during the second dispatch. */
    @RestControllerAdvice
    static class AsyncBodies implements ResponseBodyAdvice<String> {
        @Override
        public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converter) {
            return true;
        }

        @Override
        public String beforeBodyWrite(String body, MethodParameter returnType, MediaType contentType,
                                      Class<? extends HttpMessageConverter<?>> converter, ServerHttpRequest request,
                                      ServerHttpResponse response) {
            return "async".equals(body) ? body + ", written as " + Endpoints.seen() : body;
        }
    }
}
