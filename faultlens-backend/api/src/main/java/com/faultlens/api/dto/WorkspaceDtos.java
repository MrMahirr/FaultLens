package com.faultlens.api.dto;

import com.faultlens.api.workspace.WorkspaceRole;
import com.faultlens.api.workspace.WorkspaceType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Workspaces and projects accessible to the authenticated caller, and the requests that manage them.
 *
 * <p>Slugs are checked by {@code SlugPolicy}, not here, so that a bad one gets a code of its own
 * ({@code INVALID_SLUG}, {@code RESERVED_SLUG}) and not a generic validation error.
 */
public final class WorkspaceDtos {
    public static final int NAME_MAX = 100;
    private static final String NOT_BLANK = ".*\\S.*";

    private WorkspaceDtos() {
    }

    /** A project the caller may open, with the effective project role ({@code ADMIN}, {@code EDITOR} or {@code VIEWER}). */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record WorkspaceProjectResponse(Long id, String slug, String name, String role) {
    }

    /**
     * A workspace the caller is a member of, together with the projects they can access inside it.
     * {@code managed} is true when the caller's own account is a staff account of this workspace: it
     * cannot leave (the company ends it), which the screens say instead of offering a button.
     * {@code allowHostSources} says whether its sources may read the server's own files, containers and
     * cluster; without it the types DOCKER, LOCAL_FILE and KUBERNETES are refused.
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record WorkspaceResponse(Long id, String slug, String name, WorkspaceType type,
                                    WorkspaceRole role, boolean managed, boolean allowHostSources,
                                    List<WorkspaceProjectResponse> projects) {
    }

    /** A new company workspace; the caller becomes its owner. Without a slug one is made from the name. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CreateWorkspaceRequest(@NotBlank @Size(max = NAME_MAX) String name, @Size(max = 64) String slug) {
    }

    /** Only the given fields change; at least one is required. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record UpdateWorkspaceRequest(
            @Size(max = NAME_MAX) @Pattern(regexp = NOT_BLANK, message = "must not be blank") String name,
            @Size(max = 64) String slug) {
    }

    /** A new project in a workspace. Without a slug one is made from the name. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CreateProjectRequest(@NotBlank @Size(max = NAME_MAX) String name, @Size(max = 64) String slug) {
    }

    /** Only the given fields change; at least one is required. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record UpdateProjectRequest(
            @Size(max = NAME_MAX) @Pattern(regexp = NOT_BLANK, message = "must not be blank") String name,
            @Size(max = 64) String slug) {
    }

    /**
     * What a workspace holds against its limits (P11 / 22). {@code unlimited} is true for a super owner's
     * workspace, whose limits are all null. {@code resets_at} is when the daily lines start again, the
     * next UTC midnight.
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record WorkspaceUsageResponse(boolean unlimited, Instant resetsAt, Usage dailyLines, Usage projects,
                                         Usage members, Usage sources) {
    }

    /** {@code used} is null when it is not known (the counter of the day cannot be read); {@code limit} is null without limits. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Usage(Long used, Long limit) {
    }

    /**
     * A soft-deleted workspace that the caller owned and can still restore before its purge deadline (P11 / 23).
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record DeletedWorkspaceResponse(Long id, String slug, String name, WorkspaceType type,
                                           Instant deletedAt, Instant purgeAfter) {
    }
}
