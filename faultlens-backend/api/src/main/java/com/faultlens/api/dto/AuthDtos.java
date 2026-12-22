package com.faultlens.api.dto;

import com.faultlens.api.workspace.WorkspaceType;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

public final class AuthDtos {
    private AuthDtos() {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record LoginRequest(@NotBlank String username, @NotBlank String password) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record TokenResponse(String token, Instant expiresAt, boolean mustChangePassword) {
        public TokenResponse(String token, Instant expiresAt) {
            this(token, expiresAt, false);
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ProfileResponse(
            String username,
            String email,
            String role,
            boolean emailVerified,
            String locale,
            boolean hasPassword,
            String emailPending) {
    }

    /**
     * Result of a profile update. Carries a fresh token because the JWT carries the username claim:
     * after a rename the new token carries the updated username.
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ProfileUpdateResponse(
            String username,
            String email,
            String role,
            boolean emailVerified,
            String locale,
            boolean hasPassword,
            String emailPending,
            String token,
            Instant expiresAt) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record UpdateProfileRequest(
            @Size(max = 100) String username,
            @Email @Size(max = 255) String email,
            @Size(max = 256) String currentPassword,
            @Size(max = 8) String locale) {
        public UpdateProfileRequest(String username, String email) {
            this(username, email, null, null);
        }

        public UpdateProfileRequest(String username, String email, String currentPassword) {
            this(username, email, currentPassword, null);
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ChangePasswordRequest(
            @NotBlank String currentPassword,
            @NotBlank @Size(min = 8, max = 128, message = "New password must be 8-128 characters") String newPassword) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record AuthConfigResponse(
            boolean registrationEnabled,
            boolean googleEnabled,
            boolean passwordResetEnabled,
            int workspaceRestoreDays) {
        public AuthConfigResponse(
                boolean registrationEnabled,
                boolean googleEnabled,
                boolean passwordResetEnabled) {
            this(registrationEnabled, googleEnabled, passwordResetEnabled, 30);
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record RegisterRequest(
            @NotBlank String username,
            @NotBlank @Email @Size(max = 255) String email,
            @NotBlank String password,
            @NotNull WorkspaceType accountType,
            @Size(max = 100) String workspaceName,
            @Size(max = 8) String locale) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record RegistrationAcceptedResponse(String status) {
        public static final RegistrationAcceptedResponse ACCEPTED =
                new RegistrationAcceptedResponse("VERIFICATION_SENT");
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record VerifyEmailRequest(
            @NotBlank @Size(max = 256) String token,
            @NotBlank @Size(max = 256) String password) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ResendVerificationRequest(@NotBlank @Email @Size(max = 255) String email) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record EmailConfirmationAcceptedResponse(String status) {
        public static final EmailConfirmationAcceptedResponse ACCEPTED =
                new EmailConfirmationAcceptedResponse("CONFIRMATION_SENT");
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ConfirmEmailRequest(@NotBlank @Size(max = 256) String token) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ConfirmEmailResponse(String status) {
        public static final ConfirmEmailResponse CONFIRMED =
                new ConfirmEmailResponse("EMAIL_CONFIRMED");
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ConfirmEmailChangeResponse(String status) {
        public static final ConfirmEmailChangeResponse CHANGED =
                new ConfirmEmailChangeResponse("EMAIL_CHANGED");
    }

    /** {@code POST /auth/email/change/cancel}: the pending change was dropped through the old address's link. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CancelEmailChangeResponse(String status) {
        public static final CancelEmailChangeResponse CANCELLED =
                new CancelEmailChangeResponse("EMAIL_CHANGE_CANCELLED");
    }

    /**
     * {@code POST /auth/email/change/preview}: whose account a confirmation or cancel link belongs
     * to and the masked new address, so the page can show it before anything happens. Consumes nothing.
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record EmailChangePreviewResponse(String username, String newEmailMasked) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record PasswordSetupAcceptedResponse(String status) {
        public static final PasswordSetupAcceptedResponse ACCEPTED =
                new PasswordSetupAcceptedResponse("PASSWORD_SETUP_SENT");
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record DeleteAccountRequest(@Size(max = 256) String password) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record DeleteAccountResponse(String status) {
        public static final DeleteAccountResponse CONFIRMATION_SENT =
                new DeleteAccountResponse("DELETION_CONFIRMATION_SENT");
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ConfirmDeleteAccountRequest(@NotBlank @Size(max = 256) String token) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ForgotPasswordRequest(@NotBlank @Email @Size(max = 255) String email) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ForgotPasswordAcceptedResponse(String status) {
        public static final ForgotPasswordAcceptedResponse ACCEPTED =
                new ForgotPasswordAcceptedResponse("RESET_EMAIL_SENT");
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ConfirmPasswordResetRequest(
            @NotBlank @Size(max = 256) String token,
            @NotBlank @Size(max = 256) String newPassword) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ResetPasswordResponse(String status) {
        public static final ResetPasswordResponse RESET = new ResetPasswordResponse("PASSWORD_RESET");
    }
}
