package com.faultlens.api.workspace;

import com.faultlens.api.workspace.WorkspaceCatalog.ProjectRow;
import com.faultlens.common.exception.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

/**
 * Who manages workspaces and projects (P11 / A3): owners and admins of the workspace. Members, whatever
 * their role in a project, may use what they are given but not change it.
 *
 * <p>Somebody who is not in the workspace gets the answer for something that does not exist, so ids
 * cannot be probed. A member who can open the project already knows it exists and is told 403.
 */
@Component
@RequiredArgsConstructor
class WorkspaceAccessPolicy {
    private final MembershipService memberships;

    /** The caller's role in the workspace; 404 for strangers and for workspaces that do not exist. */
    WorkspaceRole requireMember(long userId, long workspaceId) {
        return memberships.workspaceRole(userId, workspaceId).orElseThrow(WorkspaceAccessPolicy::workspaceNotFound);
    }

    /** The caller's role, which must be OWNER or ADMIN (403 for a member, 404 for everybody else). */
    WorkspaceRole requireWorkspaceManager(long userId, long workspaceId) {
        WorkspaceRole role = requireMember(userId, workspaceId);
        if (role == WorkspaceRole.MEMBER) {
            throw new AccessDeniedException("Only owners and admins can manage the workspace");
        }
        return role;
    }

    void requireProjectManager(long userId, ProjectRow project) {
        WorkspaceRole role = memberships.workspaceRole(userId, project.workspaceId())
                .orElseThrow(WorkspaceAccessPolicy::projectNotFound);
        if (role == WorkspaceRole.MEMBER) {
            if (memberships.access(userId, project.id()).isEmpty()) {
                throw projectNotFound();
            }
            throw new AccessDeniedException("Only owners and admins can manage projects");
        }
    }

    static ResourceNotFoundException workspaceNotFound() {
        return new ResourceNotFoundException("Workspace not found", "WORKSPACE_NOT_FOUND");
    }

    static ResourceNotFoundException projectNotFound() {
        return new ResourceNotFoundException("Project not found", "PROJECT_NOT_FOUND");
    }
}
