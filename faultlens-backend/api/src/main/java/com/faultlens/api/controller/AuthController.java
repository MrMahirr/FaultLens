package com.faultlens.api.controller;

import com.faultlens.api.account.ClientIpResolver;
import com.faultlens.api.dto.AuthDtos.ChangePasswordRequest;
import com.faultlens.api.dto.AuthDtos.LoginRequest;
import com.faultlens.api.dto.AuthDtos.ProfileResponse;
import com.faultlens.api.dto.AuthDtos.ProfileUpdateResponse;
import com.faultlens.api.dto.AuthDtos.TokenResponse;
import com.faultlens.api.dto.AuthDtos.UpdateProfileRequest;
import com.faultlens.api.oauth.OAuthCookieFactory;
import com.faultlens.api.service.AuthService;
import com.faultlens.api.service.AuthService.AuthSession;
import com.faultlens.api.security.CurrentUser;
import com.faultlens.api.security.RefreshCookieFactory;
import com.faultlens.common.dto.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.security.Principal;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authentication. The access JWT travels in the response body (the SPA sends it as a bearer
 * header); the refresh token only ever travels in an HttpOnly, SameSite=Strict cookie scoped to
 * {@code /api/v1/auth}, so page scripts cannot read it.
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    public static final String REFRESH_COOKIE = RefreshCookieFactory.COOKIE_NAME;
    static final String COOKIE_PATH = RefreshCookieFactory.COOKIE_PATH;

    private final AuthService authService;
    private final RefreshCookieFactory refreshCookies;
    private final OAuthCookieFactory oauthCookies;
    private final ClientIpResolver clientIpResolver;

    public AuthController(AuthService authService, RefreshCookieFactory refreshCookies,
                          OAuthCookieFactory oauthCookies, ClientIpResolver clientIpResolver) {
        this.authService = authService;
        this.refreshCookies = refreshCookies;
        this.oauthCookies = oauthCookies;
        this.clientIpResolver = clientIpResolver;
    }

    /**
     * Authenticates a user: access token in the body, refresh token in the cookie.
     */
    @PostMapping("/login")
    public ResponseEntity<ApiResponse<TokenResponse>> login(@Valid @RequestBody LoginRequest request) {
        return withSession(authService.login(request));
    }

    /**
     * Rotates the refresh cookie and returns a new access token.
     */
    @PostMapping("/refresh")
    public ResponseEntity<ApiResponse<TokenResponse>> refresh(
            @CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken) {
        return withSession(authService.refresh(refreshToken));
    }

    /**
     * Revokes the refresh token and clears the refresh and OAuth2 cookies. Idempotent; needs no
     * access token.
     */
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public ResponseEntity<Void> logout(@CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken) {
        authService.logout(refreshToken);
        return clearSessionCookies();
    }

    /**
     * Bumps the user's session epoch and revokes every refresh token (including this session's),
     * clearing the refresh and OAuth2 cookies. Fails closed with 503 if Redis is unavailable.
     */
    @PostMapping("/sessions/revoke-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public ResponseEntity<Void> revokeAllSessions(Principal principal) {
        authService.revokeAllSessions(CurrentUser.require(principal).id());
        return clearSessionCookies();
    }

    private ResponseEntity<Void> clearSessionCookies() {
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, refreshCookies.clear())
                .header(HttpHeaders.SET_COOKIE, oauthCookies.clearLink())
                .header(HttpHeaders.SET_COOKIE, oauthCookies.clearState())
                .build();
    }

    /**
     * Returns the profile of the authenticated user.
     */
    @GetMapping("/profile")
    public ResponseEntity<ApiResponse<ProfileResponse>> getProfile(Principal principal) {
        return ResponseEntity.ok(ApiResponse.ok(authService.getProfile(CurrentUser.require(principal).id())));
    }

    /**
     * Updates the profile of the authenticated user. A new e-mail address is only requested (see
     * {@link AuthService#updateProfile}); such requests are rate limited (429 + Retry-After).
     */
    @PutMapping("/profile")
    public ResponseEntity<ApiResponse<ProfileUpdateResponse>> updateProfile(
            Principal principal,
            @Valid @RequestBody UpdateProfileRequest request,
            HttpServletRequest httpRequest) {
        return ResponseEntity.ok(ApiResponse.ok(authService.updateProfile(
                CurrentUser.require(principal).id(), request, clientIpResolver.resolve(httpRequest))));
    }

    /**
     * Changes the password of the authenticated user and returns a fresh token (without the
     * password-change restriction). Other sessions of the user end.
     */
    @PutMapping("/password")
    public ResponseEntity<ApiResponse<TokenResponse>> changePassword(
            Principal principal,
            @Valid @RequestBody ChangePasswordRequest request) {
        return withSession(authService.changePassword(CurrentUser.require(principal).id(), request));
    }

    private ResponseEntity<ApiResponse<TokenResponse>> withSession(AuthSession session) {
        ResponseEntity.BodyBuilder response = ResponseEntity.ok();
        if (session.refreshToken() != null) {
            response.header(HttpHeaders.SET_COOKIE, refreshCookies.issue(session.refreshToken()));
        }
        return response.body(ApiResponse.ok(session.token()));
    }
}
