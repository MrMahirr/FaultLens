package com.faultlens.api.dto;

import com.faultlens.api.workspace.WorkspaceRole;
import com.faultlens.api.workspace.WorkspaceType;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Workspaces and projects accessible to the authenticated caller.
 */
public final class WorkspaceDtos {
    private WorkspaceDtos() {
    }

    /** A project the caller may open, with the effective project role ({@code ADMIN}, {@code EDITOR} or {@code VIEWER}). */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record WorkspaceProjectResponse(Long id, String slug, String name, String role) {
    }

    /** A workspace the caller is a member of, together with the projects they can access inside it. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record WorkspaceResponse(Long id, String slug, String name, WorkspaceType type,
                                    WorkspaceRole role, List<WorkspaceProjectResponse> projects) {
    }
}
