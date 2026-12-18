package com.faultlens.api.security;

import tools.jackson.databind.ObjectMapper;
import com.faultlens.api.workspace.MembershipService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {
    /**
     * Creates the stateless JWT security chain.
     */
    /**
     * The actuator's own port (management.server.port), when one is configured. Prometheus
     * scrapes {@code /actuator/prometheus} there without credentials (P08); that port must only be
     * reachable from the monitoring network. On the main port the endpoint needs ADMIN.
     */
    @org.springframework.beans.factory.annotation.Value("${management.server.port:}")
    private String managementPort;

    private boolean onManagementPort(jakarta.servlet.http.HttpServletRequest request) {
        return managementPort != null && !managementPort.isBlank() && !"0".equals(managementPort.trim())
                ? Integer.toString(request.getLocalPort()).equals(managementPort.trim())
                : false;
    }

    @Bean
    @Order(2)
    public SecurityFilterChain securityFilterChain(HttpSecurity http, ApiKeyAuthFilter apiKeyAuthFilter,
                                                   JwtAuthFilter jwtAuthFilter, MembershipService memberships,
                                                   ObjectMapper objectMapper) throws Exception {
        return http
                .cors(org.springframework.security.config.Customizer.withDefaults())
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, authException) ->
                                SecurityErrors.write(response, objectMapper, HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHORIZED", "Authentication is required"))
                        .accessDeniedHandler((request, response, accessDeniedException) ->
                                SecurityErrors.write(response, objectMapper, HttpServletResponse.SC_FORBIDDEN, "ACCESS_DENIED", "Access denied")))
                .authorizeHttpRequests(auth -> auth
                        // WebSocket handshakes carry the JWT as a sub-protocol, not an Authorization header;
                        // they are authenticated by JwtHandshakeInterceptor (see WebSocketConfig).
                        .requestMatchers(PathPatternRequestMatcher.withDefaults().matcher("/ws/**")).permitAll()
                        .requestMatchers("/api/v1/auth/**", "/actuator/health", "/livez", "/readyz", "/swagger-ui/**", "/v3/api-docs/**", "/swagger-ui.html").permitAll()
                        .requestMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/account/delete/confirm").permitAll()
                        // The token of the link is the credential; accepting needs a signed-in account.
                        .requestMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/invitations/preview", "/api/v1/invitations/register").permitAll()
                        .requestMatchers(request -> onManagementPort(request)
                                && "/actuator/prometheus".equals(request.getRequestURI())).permitAll()
                        .requestMatchers("/actuator/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                // API keys first: a key-shaped bearer token is never treated as a JWT.
                .addFilterBefore(apiKeyAuthFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(jwtAuthFilter, ApiKeyAuthFilter.class)
                // Before the URL rules, so they already see the role of the project membership.
                .addFilterAfter(new TenantFilter(memberships, objectMapper), JwtAuthFilter.class)
                .build();
    }

    /**
     * Creates BCrypt password encoder.
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
