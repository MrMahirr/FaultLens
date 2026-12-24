package com.faultlens.api.controller;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.faultlens.api.account.AuthProperties;
import com.faultlens.api.account.ClientIpResolver;
import com.faultlens.api.dto.AuthDtos.LoginRequest;
import com.faultlens.api.dto.AuthDtos.ProfileUpdateResponse;
import com.faultlens.api.dto.AuthDtos.TokenResponse;
import com.faultlens.api.dto.AuthDtos.UpdateProfileRequest;
import com.faultlens.api.exception.GlobalExceptionHandler;
import com.faultlens.api.exception.ServiceUnavailableException;
import com.faultlens.api.oauth.OAuthCookieFactory;
import com.faultlens.api.security.CurrentUser;
import com.faultlens.api.security.LoginLockedException;
import com.faultlens.api.security.RefreshCookieFactory;
import com.faultlens.api.service.AuthService;
import com.faultlens.api.service.AuthService.AuthSession;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;

class AuthControllerTest {
    private MockMvc mockMvc;
    private AuthService authService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        authService = mock(AuthService.class);
        RefreshCookieFactory refreshCookies = new RefreshCookieFactory(true, Duration.ofDays(7));
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new AuthController(authService, refreshCookies, new OAuthCookieFactory(refreshCookies),
                                new ClientIpResolver(new AuthProperties())))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    private static AuthSession session(String access, String refresh) {
        return new AuthSession(new TokenResponse(access, Instant.now().plusSeconds(900)), refresh);
    }

    @Test
    void loginReturnsTheAccessTokenAndSetsAnHttpOnlyRefreshCookie() throws Exception {
        when(authService.login(any(LoginRequest.class))).thenReturn(session("access-token", "refresh-1"));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest("admin", "password"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token").value("access-token"))
                .andExpect(jsonPath("$.data.expires_at").exists())
                .andExpect(jsonPath("$.data.refresh_token").doesNotExist())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, allOf(
                        containsString("faultlens_refresh=refresh-1"),
                        containsString("HttpOnly"),
                        containsString("Secure"),
                        containsString("SameSite=Strict"),
                        containsString("Path=/api/v1/auth"),
                        containsString("Max-Age=604800"))));
    }

    @Test
    void refreshReadsTheCookieAndRotatesIt() throws Exception {
        when(authService.refresh("refresh-1")).thenReturn(session("new-access-token", "refresh-2"));

        mockMvc.perform(post("/api/v1/auth/refresh").cookie(new Cookie("faultlens_refresh", "refresh-1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token").value("new-access-token"))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("faultlens_refresh=refresh-2")));
    }

    @Test
    void refreshWithoutAValidCookieIs401() throws Exception {
        when(authService.refresh(null)).thenThrow(new BadCredentialsException("Session expired"));

        mockMvc.perform(post("/api/v1/auth/refresh")).andExpect(status().isUnauthorized());
    }

    @Test
    void logoutRevokesAndClearsTheCookie() throws Exception {
        mockMvc.perform(post("/api/v1/auth/logout").cookie(new Cookie("faultlens_refresh", "refresh-1")))
                .andExpect(status().isNoContent())
                .andExpect(header().stringValues(HttpHeaders.SET_COOKIE, allOf(
                        hasItem(allOf(containsString("faultlens_refresh="), containsString("Max-Age=0"))),
                        hasItem(allOf(
                                containsString("fl_oauth_link="),
                                containsString("Path=/api/v1/auth/oauth2"),
                                containsString("Max-Age=0"))),
                        hasItem(allOf(
                                containsString("fl_oauth_state="),
                                containsString("Path=/api/v1/auth/oauth2"),
                                containsString("Max-Age=0"))))));

        verify(authService).logout("refresh-1");
    }

    @Test
    void revokeAllSessionsClearsCookiesAndPropagates503WhenRedisIsDown() throws Exception {
        var principal = new UsernamePasswordAuthenticationToken(new CurrentUser(42L, "alice"), null, List.of());
        mockMvc.perform(post("/api/v1/auth/sessions/revoke-all").principal(principal))
                .andExpect(status().isNoContent())
                .andExpect(header().stringValues(HttpHeaders.SET_COOKIE, allOf(
                        hasItem(allOf(containsString("faultlens_refresh="), containsString("Max-Age=0"))),
                        hasItem(allOf(containsString("fl_oauth_link="), containsString("Max-Age=0"))),
                        hasItem(allOf(containsString("fl_oauth_state="), containsString("Max-Age=0"))))));
        verify(authService).revokeAllSessions(42L);

        doThrow(new ServiceUnavailableException("Redis down", "SERVICE_UNAVAILABLE"))
                .when(authService).revokeAllSessions(42L);
        mockMvc.perform(post("/api/v1/auth/sessions/revoke-all").principal(principal))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("SERVICE_UNAVAILABLE"));
    }

    @Test
    void lockedLoginIs429WithRetryAfter() throws Exception {
        when(authService.login(any(LoginRequest.class))).thenThrow(new LoginLockedException(Duration.ofMinutes(15)));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest("admin", "x"))))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "900"))
                .andExpect(jsonPath("$.error.code").value("LOGIN_LOCKED"));
    }

    @Test
    void updateProfileAcceptsLocaleOnlyBodyWithoutUsername() throws Exception {
        var principal = new UsernamePasswordAuthenticationToken(new CurrentUser(42L, "alice"), null, List.of());
        when(authService.updateProfile(eq(42L), any(UpdateProfileRequest.class), anyString()))
                .thenReturn(new ProfileUpdateResponse(
                        "alice", "alice@example.test", "VIEWER", true, "en", true, null,
                        "fresh-jwt", Instant.now().plusSeconds(900)));

        mockMvc.perform(put("/api/v1/auth/profile")
                        .principal(principal)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"locale\":\"en\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value("alice"))
                .andExpect(jsonPath("$.data.locale").value("en"));

        verify(authService).updateProfile(eq(42L), eq(new UpdateProfileRequest(null, null, null, "en")), anyString());
    }
}
