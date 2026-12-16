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
    public record ProfileResponse(String username, String email, String role, boolean emailVerified) {
    }

    /**
     * Result of a profile update. Carries a fresh token because the JWT subject is the username:
     * after a rename the old token no longer identifies the user.
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ProfileUpdateResponse(
            String username,
            String email,
            String role,
            boolean emailVerified,
            String token,
            Instant expiresAt) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record UpdateProfileRequest(
            @NotBlank @Size(max = 100) String username,
            @Email @Size(max = 255) String email,
            @Size(max = 256) String currentPassword) {
        public UpdateProfileRequest(String username, String email) {
            this(username, email, null);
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
            boolean passwordResetEnabled) {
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
