package com.faultlens.api.controller;

import com.faultlens.api.account.ClientIpResolver;
import com.faultlens.api.account.RegistrationService;
import com.faultlens.api.dto.AuthDtos.AuthConfigResponse;
import com.faultlens.api.dto.AuthDtos.RegisterRequest;
import com.faultlens.api.dto.AuthDtos.RegistrationAcceptedResponse;
import com.faultlens.api.dto.AuthDtos.ResendVerificationRequest;
import com.faultlens.api.dto.AuthDtos.TokenResponse;
import com.faultlens.api.dto.AuthDtos.VerifyEmailRequest;
import com.faultlens.api.service.AuthService.AuthSession;
import com.faultlens.common.dto.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public account registration and e-mail verification endpoints (P11 / 13).
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AccountController {
    private final RegistrationService registrationService;
    private final ClientIpResolver clientIpResolver;
    private final boolean secureCookie;
    private final Duration refreshTtl;

    public AccountController(
            RegistrationService registrationService,
            ClientIpResolver clientIpResolver,
            @Value("${faultlens.auth.refresh-cookie-secure:true}") boolean secureCookie,
            @Value("${faultlens.auth.refresh-ttl:P7D}") Duration refreshTtl) {
        this.registrationService = registrationService;
        this.clientIpResolver = clientIpResolver;
        this.secureCookie = secureCookie;
        this.refreshTtl = refreshTtl;
    }

    /** Public authentication capabilities so the UI can show/hide registration and Google sign-in. */
    @GetMapping("/config")
    public ResponseEntity<ApiResponse<AuthConfigResponse>> config() {
        return ResponseEntity.ok(ApiResponse.ok(registrationService.config()));
    }

    /**
     * Registers a new unverified account and dispatches a verification e-mail (or an
     * already-registered notice when the address already exists). Always answers 202 with the same
     * body so e-mail addresses cannot be enumerated.
     */
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ResponseEntity<ApiResponse<RegistrationAcceptedResponse>> register(
            @Valid @RequestBody RegisterRequest request,
            HttpServletRequest httpRequest) {
        String clientIp = clientIpResolver.resolve(httpRequest);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.ok(registrationService.register(request, clientIp)));
    }

    /**
     * Verifies an account's e-mail with its one-time token, creates its initial workspace and
     * {@code Genel} project, and signs the user in (access JWT + HttpOnly refresh cookie).
     */
    @PostMapping("/verify-email")
    public ResponseEntity<ApiResponse<TokenResponse>> verifyEmail(
            @Valid @RequestBody VerifyEmailRequest request,
            HttpServletRequest httpRequest) {
        AuthSession session = registrationService.verifyEmail(request, clientIpResolver.resolve(httpRequest));
        ResponseEntity.BodyBuilder response = ResponseEntity.ok();
        if (session.refreshToken() != null) {
            response.header(HttpHeaders.SET_COOKIE, cookie(session.refreshToken(), refreshTtl));
        }
        return response.body(ApiResponse.ok(session.token()));
    }

    /**
     * Re-dispatches a verification link for an unverified account. Always answers 202 with the same
     * body whether or not the e-mail exists or is already verified.
     */
    @PostMapping("/resend-verification")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ResponseEntity<ApiResponse<RegistrationAcceptedResponse>> resendVerification(
            @Valid @RequestBody ResendVerificationRequest request,
            HttpServletRequest httpRequest) {
        String clientIp = clientIpResolver.resolve(httpRequest);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.ok(registrationService.resendVerification(request, clientIp)));
    }

    private String cookie(String value, Duration maxAge) {
        return ResponseCookie.from(AuthController.REFRESH_COOKIE, value)
                .httpOnly(true)
                .secure(secureCookie)
                .sameSite("Strict")
                .path(AuthController.COOKIE_PATH)
                .maxAge(maxAge)
                .build()
                .toString();
    }
}
