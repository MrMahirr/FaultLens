package com.faultlens.api.dto;

import com.faultlens.api.dto.WorkspaceMemberDtos.ProjectRoleAssignment;
import com.faultlens.api.workspace.InvitationStatus;
import com.faultlens.api.workspace.WorkspaceRole;
import com.faultlens.api.workspace.WorkspaceType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Invitations to a workspace, for its managers and for the person who was invited (P11 / 19).
 *
 * <p>The token is only ever in the mail: no answer carries it, and it is sent in request bodies, never
 * in a path or query, which end up in logs.
 */
public final class InvitationDtos {
    private InvitationDtos() {
    }

    /**
     * Invites an address. {@code locale} is the language of the mail ({@code tr} or {@code en}); without
     * it the inviter's own is used. {@code project_roles} follow the rules of staff accounts.
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CreateInvitationRequest(
            @NotBlank @Email @Size(max = 255) String email,
            @NotBlank @Pattern(regexp = WorkspaceMemberDtos.MEMBER_ROLE, message = WorkspaceMemberDtos.MEMBER_ROLE_MESSAGE)
            String role,
            @Size(max = WorkspaceMemberDtos.MAX_PROJECT_ROLES) List<@NotNull @Valid ProjectRoleAssignment> projectRoles,
            @Size(max = 8) String locale) {
    }

    /**
     * An open invitation as the managers see it. It says nothing about whether the address has an
     * account. {@code project_roles} lists live projects only; {@code invited_by} is the inviter's
     * username, null when that account is gone; {@code locale} is null when nobody chose a language.
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record InvitationResponse(long id, String email, WorkspaceRole role, List<ProjectRoleAssignment> projectRoles,
                                     String locale, InvitationStatus status, String invitedBy, Instant createdAt,
                                     Instant expiresAt) {
    }

    /** The token of an invitation link. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record InvitationTokenRequest(@NotBlank @Size(max = 256) String token) {
    }

    /**
     * What the holder of a link is invited to. {@code account_exists}: the address has an account, which
     * signs in and accepts; otherwise the person registers with the link.
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record InvitationPreviewResponse(String workspaceName, WorkspaceType workspaceType, String inviterUsername,
                                            String emailMasked, WorkspaceRole role, Instant expiresAt,
                                            boolean accountExists) {
    }

    /** A new account for the invited address; username and password follow the rules of registration. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record RegisterInvitedRequest(
            @NotBlank @Size(max = 256) String token,
            @NotBlank @Size(max = 100) String username,
            @NotBlank @Size(max = 256) String password,
            @Size(max = 8) String locale) {
    }
}
