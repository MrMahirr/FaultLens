package com.faultlens.api.dto;

import com.faultlens.api.workspace.WorkspaceRole;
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
 * The members of a workspace and the requests that manage them (P11 / 18).
 *
 * <p>Usernames, e-mail addresses and passwords are checked by the account policies, not here, so a
 * bad one gets its own code ({@code INVALID_USERNAME}, {@code RESERVED_USERNAME}, {@code INVALID_EMAIL},
 * {@code PASSWORD_TOO_SHORT}, {@code PASSWORD_TOO_LONG}) as at registration.
 */
public final class WorkspaceMemberDtos {
    /** A member is made an admin or a member; an owner only by a transfer of ownership. */
    static final String MEMBER_ROLE = "ADMIN|MEMBER";
    static final String MEMBER_ROLE_MESSAGE = "Role must be ADMIN or MEMBER; ownership is handed over with transfer-ownership";
    static final String PROJECT_ROLE = "EDITOR|VIEWER";
    static final String PROJECT_ROLE_MESSAGE = "Project role must be EDITOR or VIEWER";
    /** More than enough for one workspace; bounds the work of one request. */
    static final int MAX_PROJECT_ROLES = 500;

    private WorkspaceMemberDtos() {
    }

    /** The role of a member in one project of the workspace. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ProjectRoleAssignment(
            @NotNull Long projectId,
            @NotBlank @Pattern(regexp = PROJECT_ROLE, message = PROJECT_ROLE_MESSAGE) String role) {
    }

    /**
     * One member of the workspace. {@code managed}: the workspace made the account (staff), so it may
     * reset its password and removing it closes the account. {@code pending_email} and
     * {@code must_change_password} are only reported for such accounts (null / false for everyone else).
     * {@code project_roles} lists the member's live projects of this workspace; owners and admins are
     * admins of every project whatever is listed.
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record WorkspaceMemberResponse(long userId, String username, String email, String pendingEmail,
                                          WorkspaceRole role, boolean managed, boolean mustChangePassword,
                                          Instant joinedAt, List<ProjectRoleAssignment> projectRoles) {
    }

    /**
     * A new staff account of a company workspace. The client chooses the temporary password, shows it
     * once and hands it over; the account has to replace it at its first sign-in.
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CreateStaffRequest(
            @NotBlank @Size(max = 100) String username,
            @Email @Size(max = 255) String email,
            @NotBlank @Pattern(regexp = MEMBER_ROLE, message = MEMBER_ROLE_MESSAGE) String role,
            @Size(max = MAX_PROJECT_ROLES) List<@NotNull @Valid ProjectRoleAssignment> projectRoles,
            @NotBlank @Size(max = 256) String temporaryPassword) {
    }

    /** Only the given fields change; {@code project_roles} replaces the member's project roles. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record UpdateMemberRequest(
            @Pattern(regexp = MEMBER_ROLE, message = MEMBER_ROLE_MESSAGE) String role,
            @Size(max = MAX_PROJECT_ROLES) List<@NotNull @Valid ProjectRoleAssignment> projectRoles) {
    }

    /** A new temporary password for a staff account. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ResetMemberPasswordRequest(@NotBlank @Size(max = 256) String temporaryPassword) {
    }

    /** The member who becomes the owner; the current owner becomes an admin. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record TransferOwnershipRequest(@NotNull Long userId) {
    }
}
