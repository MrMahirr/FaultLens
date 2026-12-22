package com.faultlens.api.workspace;

import com.faultlens.api.alarm.AlarmRulesChangedEvent;
import com.faultlens.api.dto.WorkspaceDtos.CreateProjectRequest;
import com.faultlens.api.dto.WorkspaceDtos.UpdateProjectRequest;
import com.faultlens.api.dto.WorkspaceDtos.WorkspaceProjectResponse;
import com.faultlens.api.quota.QuotaService;
import com.faultlens.api.workspace.WorkspaceCatalog.ProjectRow;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.FaultLensException;
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.TenantContext;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Creates, changes and deletes projects (P11 / 11).
 *
 * <p>Deleting is soft (ADR 0005): in one transaction the project stops existing for every access
 * check, the last project of the workspace is protected, and sources, keys and rules are switched off,
 * so nothing keeps working in a project nobody can open. The rows stay until the purge job of task 23.
 * The workspace row is locked first, so two deletions cannot both see "one more project left".
 */
@Service
@RequiredArgsConstructor
public class ProjectService {
    /** Owners and admins of a workspace are admins of each of its projects. */
    private static final String MANAGER_ROLE = "ADMIN";

    private final WorkspaceCatalog catalog;
    private final WorkspaceAccessPolicy policy;
    private final TransactionTemplate transaction;
    private final ApplicationEventPublisher events;
    private final QuotaService quota;

    public WorkspaceProjectResponse create(long userId, long workspaceId, CreateProjectRequest request) {
        policy.requireWorkspaceManager(userId, workspaceId);
        String name = request.name().trim();
        try {
            return transaction.execute(status -> {
                catalog.lockWorkspace(workspaceId)
                        .orElseThrow(() -> new ResourceNotFoundException("Workspace not found", "WORKSPACE_NOT_FOUND"));
                policy.requireWorkspaceManager(userId, workspaceId);
                quota.requireRoomForProject(workspaceId);
                String slug = SlugPolicy.claim(request.slug(), name, taken -> catalog.projectSlugTaken(workspaceId, taken));
                long id = catalog.insertProject(workspaceId, slug, name);
                return new WorkspaceProjectResponse(id, slug, name, MANAGER_ROLE);
            });
        } catch (DataIntegrityViolationException race) {
            SlugPolicy.claim(request.slug(), name, taken -> catalog.projectSlugTaken(workspaceId, taken));
            throw race;
        }
    }

    public WorkspaceProjectResponse update(long userId, long projectId, UpdateProjectRequest request) {
        WorkspaceService.requireChange(request.name(), request.slug());
        ProjectRow found = requireManaged(userId, projectId);
        try {
            return transaction.execute(status -> {
                catalog.lockWorkspace(found.workspaceId())
                        .orElseThrow(WorkspaceAccessPolicy::projectNotFound);
                ProjectRow current = catalog.findProject(projectId).orElseThrow(WorkspaceAccessPolicy::projectNotFound);
                policy.requireProjectManager(userId, current);
                String name = request.name() == null ? current.name() : request.name().trim();
                String slug = request.slug() == null || request.slug().trim().equals(current.slug())
                        ? current.slug()
                        : SlugPolicy.claim(request.slug(), name,
                                taken -> catalog.projectSlugTaken(current.workspaceId(), taken));
                catalog.updateProject(projectId, slug, name);
                return new WorkspaceProjectResponse(projectId, slug, name, MANAGER_ROLE);
            });
        } catch (DataIntegrityViolationException race) {
            if (request.slug() != null) {
                SlugPolicy.claim(request.slug(), "", taken -> catalog.projectSlugTaken(found.workspaceId(), taken));
            }
            throw race;
        }
    }

    /**
     * Deletes the project once the caller has typed its name. The statements on project data run in
     * the scope of that project: its row level security would otherwise hide the rows from them.
     */
    public void delete(long userId, long projectId, String confirmName) {
        ProjectRow found = requireManaged(userId, projectId);
        TenantContext.runAs(found.workspaceId(), found.id(), () -> transaction.executeWithoutResult(status -> {
            catalog.lockWorkspace(found.workspaceId()).orElseThrow(WorkspaceAccessPolicy::projectNotFound);
            ProjectRow current = catalog.findProject(projectId).orElseThrow(WorkspaceAccessPolicy::projectNotFound);
            policy.requireProjectManager(userId, current);
            if (current.id() == DefaultWorkspaceMembership.DEFAULT_PROJECT_ID) {
                throw new ConflictException("The default project cannot be deleted", "DEFAULT_PROJECT");
            }
            if (catalog.liveProjects(current.workspaceId()) <= 1) {
                throw new ConflictException("The last project of a workspace cannot be deleted", "LAST_PROJECT");
            }
            if (confirmName == null || !current.name().equals(confirmName.trim())) {
                throw new FaultLensException("Type the name of the project to delete it", "CONFIRMATION_MISMATCH");
            }
            List<Long> users = catalog.usersWithAccess(projectId);
            catalog.markDeleted(projectId);
            catalog.deactivateProjectData(current.workspaceId(), projectId);
            events.publishEvent(new AlarmRulesChangedEvent(projectId));
            users.forEach(user -> events.publishEvent(new MembershipChangedEvent(user)));
        }));
    }

    private ProjectRow requireManaged(long userId, long projectId) {
        ProjectRow project = catalog.findProject(projectId).orElseThrow(WorkspaceAccessPolicy::projectNotFound);
        policy.requireProjectManager(userId, project);
        return project;
    }
}
