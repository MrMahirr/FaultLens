package com.faultlens.api.controller;

import com.faultlens.api.account.ClientIpResolver;
import com.faultlens.api.account.EmailChangeService;
import com.faultlens.api.account.EmailConfirmationService;
import com.faultlens.api.account.PasswordResetService;
import com.faultlens.api.account.RegistrationService;
import com.faultlens.api.dto.AuthDtos.AuthConfigResponse;
import com.faultlens.api.dto.AuthDtos.CancelEmailChangeResponse;
import com.faultlens.api.dto.AuthDtos.ConfirmEmailChangeResponse;
import com.faultlens.api.dto.AuthDtos.ConfirmEmailRequest;
import com.faultlens.api.dto.AuthDtos.ConfirmEmailResponse;
import com.faultlens.api.dto.AuthDtos.ConfirmPasswordResetRequest;
import com.faultlens.api.dto.AuthDtos.EmailChangePreviewResponse;
import com.faultlens.api.dto.AuthDtos.EmailConfirmationAcceptedResponse;
import com.faultlens.api.dto.AuthDtos.ForgotPasswordAcceptedResponse;
import com.faultlens.api.dto.AuthDtos.ForgotPasswordRequest;
import com.faultlens.api.dto.AuthDtos.PasswordSetupAcceptedResponse;
import com.faultlens.api.dto.AuthDtos.RegisterRequest;
import com.faultlens.api.dto.AuthDtos.RegistrationAcceptedResponse;
import com.faultlens.api.dto.AuthDtos.ResendVerificationRequest;
import com.faultlens.api.dto.AuthDtos.ResetPasswordResponse;
import com.faultlens.api.dto.AuthDtos.TokenResponse;
import com.faultlens.api.dto.AuthDtos.VerifyEmailRequest;
import com.faultlens.api.security.CurrentUser;
import com.faultlens.api.security.RefreshCookieFactory;
import com.faultlens.api.service.AuthService.AuthSession;
import com.faultlens.common.dto.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.security.Principal;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Account registration, e-mail verification/confirmation, and password reset endpoints (P11 / 13–14).
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AccountController {
    private final RegistrationService registrationService;
    private final PasswordResetService passwordResetService;
    private final EmailConfirmationService emailConfirmationService;
    private final EmailChangeService emailChangeService;
    private final ClientIpResolver clientIpResolver;
    private final RefreshCookieFactory refreshCookies;

    public AccountController(
            RegistrationService registrationService,
            PasswordResetService passwordResetService,
            EmailConfirmationService emailConfirmationService,
            EmailChangeService emailChangeService,
            ClientIpResolver clientIpResolver,
            RefreshCookieFactory refreshCookies) {
        this.registrationService = registrationService;
        this.passwordResetService = passwordResetService;
        this.emailConfirmationService = emailConfirmationService;
        this.emailChangeService = emailChangeService;
        this.clientIpResolver = clientIpResolver;
        this.refreshCookies = refreshCookies;
    }

    /** Public authentication capabilities so the UI can show/hide registration and password reset. */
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
            response.header(HttpHeaders.SET_COOKIE, refreshCookies.issue(session.refreshToken()));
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

    /**
     * Requests an e-mail confirmation link for the authenticated activated account's current
     * e-mail address. Uses {@code EMAIL_CONFIRM} tokens, separate from sign-up verification.
     */
    @PostMapping("/email/verification")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ResponseEntity<ApiResponse<EmailConfirmationAcceptedResponse>> requestEmailVerification(
            Principal principal,
            HttpServletRequest httpRequest) {
        long userId = CurrentUser.require(principal).id();
        String clientIp = clientIpResolver.resolve(httpRequest);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.ok(emailConfirmationService.requestConfirmation(userId, clientIp)));
    }

    /**
     * Confirms an activated account's e-mail address with a single-use {@code EMAIL_CONFIRM}
     * token. Works whether authenticated or not and never signs anyone in.
     */
    @PostMapping("/email/confirm")
    public ResponseEntity<ApiResponse<ConfirmEmailResponse>> confirmEmail(
            @Valid @RequestBody ConfirmEmailRequest request,
            HttpServletRequest httpRequest) {
        String clientIp = clientIpResolver.resolve(httpRequest);
        return ResponseEntity.ok(ApiResponse.ok(emailConfirmationService.confirmEmail(request, clientIp)));
    }

    /**
     * Confirms a pending e-mail address change using a single-use {@code EMAIL_CHANGE} token.
     * Public and rate-limited per IP; never signs anyone in.
     */
    @PostMapping("/email/change/confirm")
    public ResponseEntity<ApiResponse<ConfirmEmailChangeResponse>> confirmEmailChange(
            @Valid @RequestBody ConfirmEmailRequest request,
            HttpServletRequest httpRequest) {
        String clientIp = clientIpResolver.resolve(httpRequest);
        return ResponseEntity.ok(ApiResponse.ok(emailChangeService.confirmEmailChange(request, clientIp)));
    }

    /**
     * Shows which account an {@code EMAIL_CHANGE} or {@code EMAIL_CHANGE_CANCEL} link belongs to
     * (username and masked new address) without consuming it. Public and rate-limited per IP.
     */
    @PostMapping("/email/change/preview")
    public ResponseEntity<ApiResponse<EmailChangePreviewResponse>> previewEmailChange(
            @Valid @RequestBody ConfirmEmailRequest request,
            HttpServletRequest httpRequest) {
        String clientIp = clientIpResolver.resolve(httpRequest);
        return ResponseEntity.ok(ApiResponse.ok(emailChangeService.preview(request, clientIp)));
    }

    /**
     * Cancels a pending e-mail change through the single-use {@code EMAIL_CHANGE_CANCEL} link mailed
     * to the old address. Public and rate-limited per IP; never signs anyone in.
     */
    @PostMapping("/email/change/cancel")
    public ResponseEntity<ApiResponse<CancelEmailChangeResponse>> cancelEmailChange(
            @Valid @RequestBody ConfirmEmailRequest request,
            HttpServletRequest httpRequest) {
        String clientIp = clientIpResolver.resolve(httpRequest);
        return ResponseEntity.ok(ApiResponse.ok(emailChangeService.cancelWithLink(request, clientIp)));
    }

    /**
     * Cancels any pending e-mail change for the authenticated account and burns its open links.
     */
    @DeleteMapping("/email/pending")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public ResponseEntity<Void> cancelPendingEmail(Principal principal) {
        emailChangeService.cancelPendingEmail(CurrentUser.require(principal).id());
        return ResponseEntity.noContent().build();
    }

    /**
     * Sends a password-setup link (reusing the password reset flow) to the verified e-mail address
     * of an authenticated passwordless account. Accounts with a password receive 409
     * {@code PASSWORD_ALREADY_SET}.
     */
    @PostMapping("/password/setup")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ResponseEntity<ApiResponse<PasswordSetupAcceptedResponse>> requestPasswordSetup(
            Principal principal,
            HttpServletRequest httpRequest) {
        long userId = CurrentUser.require(principal).id();
        String clientIp = clientIpResolver.resolve(httpRequest);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.ok(passwordResetService.requestPasswordSetup(userId, clientIp)));
    }

    /**
     * Requests a password reset link for an eligible account. Always answers 202 with the same
     * body regardless of whether the address exists, is unverified, is passwordless, or is
     * company-managed.
     */
    @PostMapping("/forgot-password")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ResponseEntity<ApiResponse<ForgotPasswordAcceptedResponse>> forgotPassword(
            @Valid @RequestBody ForgotPasswordRequest request,
            HttpServletRequest httpRequest) {
        String clientIp = clientIpResolver.resolve(httpRequest);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.ok(passwordResetService.forgotPassword(request, clientIp)));
    }

    /**
     * Resets an account's password using a single-use reset token, revokes all existing sessions,
     * clears login lockout, and clears any existing refresh cookie. Does not sign the user in.
     */
    @PostMapping("/reset-password")
    public ResponseEntity<ApiResponse<ResetPasswordResponse>> resetPassword(
            @Valid @RequestBody ConfirmPasswordResetRequest request,
            HttpServletRequest httpRequest) {
        String clientIp = clientIpResolver.resolve(httpRequest);
        ResetPasswordResponse body = passwordResetService.resetPassword(request, clientIp);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, refreshCookies.clear())
                .body(ApiResponse.ok(body));
    }
}
