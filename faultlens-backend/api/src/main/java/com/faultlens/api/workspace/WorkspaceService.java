package com.faultlens.api.workspace;

import com.faultlens.api.dto.WorkspaceDtos.CreateWorkspaceRequest;
import com.faultlens.api.dto.WorkspaceDtos.UpdateWorkspaceRequest;
import com.faultlens.api.dto.WorkspaceDtos.WorkspaceResponse;
import com.faultlens.api.workspace.WorkspaceCatalog.WorkspaceRow;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.FaultLensException;
import com.faultlens.common.exception.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Creates and changes workspaces (P11 / 11, 20). Deleting one and handing it over belong to task 23.
 *
 * <p>Two requests may pick the same slug: the database decides, and the loser is answered like
 * somebody who chose a taken slug (409 with the next free one), not with a server error.
 */
@Service
@RequiredArgsConstructor
public class WorkspaceService {
    /** A workspace starts with one project: the last one cannot be deleted, so there is never none. */
    static final String FIRST_PROJECT_SLUG = "default";
    static final String FIRST_PROJECT_NAME = "Default";

    private final WorkspaceCatalog catalog;
    private final MembershipService memberships;
    private final DefaultWorkspaceMembership admins;
    private final WorkspaceAccessPolicy policy;
    private final TransactionTemplate transaction;

    /** A company workspace of the caller, who becomes its owner. */
    public WorkspaceResponse create(long userId, CreateWorkspaceRequest request) {
        String name = request.name().trim();
        long workspaceId;
        try {
            workspaceId = transaction.execute(status -> {
                // Still a platform admin now, and not being deleted at the same time.
                admins.requireActingAdmin(userId);
                String slug = SlugPolicy.claim(request.slug(), name, catalog::workspaceSlugTaken);
                long id = catalog.insertWorkspace(slug, name);
                catalog.insertMember(id, userId, WorkspaceRole.OWNER);
                catalog.insertProject(id, FIRST_PROJECT_SLUG, FIRST_PROJECT_NAME);
                return id;
            });
        } catch (DataIntegrityViolationException race) {
            SlugPolicy.claim(request.slug(), name, catalog::workspaceSlugTaken);
            throw race;
        }
        return memberships.workspaceOf(userId, workspaceId).orElseThrow();
    }

    /** Renames the workspace and/or changes its address. */
    public WorkspaceResponse update(long userId, long workspaceId, UpdateWorkspaceRequest request) {
        requireChange(request.name(), request.slug());
        policy.requireWorkspaceManager(userId, workspaceId);
        try {
            transaction.executeWithoutResult(status -> {
                WorkspaceRow current = catalog.lockWorkspace(workspaceId)
                        .orElseThrow(() -> new ResourceNotFoundException("Workspace not found", "WORKSPACE_NOT_FOUND"));
                policy.requireWorkspaceManager(userId, workspaceId);
                String name = request.name() == null ? current.name() : request.name().trim();
                String slug = request.slug() == null || request.slug().trim().equals(current.slug())
                        ? current.slug()
                        : SlugPolicy.claim(request.slug(), name, catalog::workspaceSlugTaken);
                catalog.updateWorkspace(workspaceId, slug, name);
            });
        } catch (DataIntegrityViolationException race) {
            if (request.slug() != null) {
                SlugPolicy.claim(request.slug(), "", catalog::workspaceSlugTaken);
            }
            throw race;
        }
        return memberships.workspaceOf(userId, workspaceId).orElseThrow();
    }

    /**
     * Turns a personal workspace into a company workspace, once and never back: only then can it have
     * staff accounts. Only an owner does it; the type is read and written under the workspace's row
     * lock, so two requests cannot both succeed.
     */
    public WorkspaceResponse convertToCompany(long userId, long workspaceId) {
        requireOwner(userId, workspaceId);
        transaction.executeWithoutResult(status -> {
            WorkspaceRow current = catalog.lockWorkspace(workspaceId)
                    .orElseThrow(() -> new ResourceNotFoundException("Workspace not found", "WORKSPACE_NOT_FOUND"));
            requireOwner(userId, workspaceId);
            if (current.type() == WorkspaceType.COMPANY) {
                throw new ConflictException("The workspace is a company workspace already", "ALREADY_COMPANY");
            }
            catalog.updateWorkspaceType(workspaceId, WorkspaceType.COMPANY);
        });
        return memberships.workspaceOf(userId, workspaceId).orElseThrow();
    }

    /** The caller must be an owner: 403 for a member or an admin, 404 for everybody else. */
    private void requireOwner(long userId, long workspaceId) {
        if (policy.requireMember(userId, workspaceId) != WorkspaceRole.OWNER) {
            throw new AccessDeniedException("Only an owner can change the type of the workspace");
        }
    }

    static void requireChange(String name, String slug) {
        if (slug != null) {
            // A blank slug is a mistake, not a request to make one from the name (that is for creating).
            SlugPolicy.requireUsable(slug.trim());
        }
        if (name == null && slug == null) {
            throw new FaultLensException("Give a name or a slug to change", "EMPTY_UPDATE");
        }
    }
}
