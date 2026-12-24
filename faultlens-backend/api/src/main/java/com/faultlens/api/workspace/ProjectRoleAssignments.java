package com.faultlens.api.workspace;

import com.faultlens.api.dto.WorkspaceMemberDtos.ProjectRoleAssignment;
import com.faultlens.common.exception.FaultLensException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * The rules of the project roles somebody is given in a workspace, as a member, a staff account
 * (P11 / 18) or by an invitation (P11 / 19): each project once, and only live projects of the workspace.
 */
@Component
@RequiredArgsConstructor
class ProjectRoleAssignments {
    private final WorkspaceMembers members;

    /** The given roles, none for null; {@code 400 DUPLICATE_PROJECT} when a project is named twice. */
    static List<ProjectRoleAssignment> distinct(List<ProjectRoleAssignment> projectRoles) {
        if (projectRoles == null) {
            return List.of();
        }
        Set<Long> seen = new HashSet<>();
        for (ProjectRoleAssignment assignment : projectRoles) {
            if (!seen.add(assignment.projectId())) {
                throw new FaultLensException("A project may be given only once", "DUPLICATE_PROJECT");
            }
        }
        return List.copyOf(projectRoles);
    }

    /** Every named project is a live project of this workspace; 404 alike for unknown and foreign ones. */
    void requireLive(long workspaceId, List<ProjectRoleAssignment> projectRoles) {
        if (live(workspaceId, projectRoles).size() != projectRoles.size()) {
            throw WorkspaceAccessPolicy.projectNotFound();
        }
    }

    /** Those of the roles whose project is (still) a live project of the workspace. */
    List<ProjectRoleAssignment> live(long workspaceId, List<ProjectRoleAssignment> projectRoles) {
        Set<Long> live = members.liveProjects(workspaceId,
                projectRoles.stream().map(ProjectRoleAssignment::projectId).toList());
        return projectRoles.stream().filter(assignment -> live.contains(assignment.projectId())).toList();
    }
}
