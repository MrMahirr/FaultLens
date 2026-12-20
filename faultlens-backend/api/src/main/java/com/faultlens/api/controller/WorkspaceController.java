package com.faultlens.api.controller;

import com.faultlens.api.dto.WorkspaceDtos.CreateProjectRequest;
import com.faultlens.api.dto.WorkspaceDtos.CreateWorkspaceRequest;
import com.faultlens.api.dto.WorkspaceDtos.UpdateWorkspaceRequest;
import com.faultlens.api.dto.WorkspaceDtos.WorkspaceProjectResponse;
import com.faultlens.api.dto.WorkspaceDtos.WorkspaceResponse;
import com.faultlens.api.dto.WorkspaceDtos.WorkspaceUsageResponse;
import com.faultlens.api.security.CurrentUser;
import com.faultlens.api.security.Roles;
import com.faultlens.api.workspace.MembershipService;
import com.faultlens.api.workspace.ProjectService;
import com.faultlens.api.workspace.WorkspaceService;
import com.faultlens.api.workspace.WorkspaceUsageService;
import com.faultlens.common.dto.ApiResponse;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * User-scoped workspaces endpoint (P11 / 10, 11): lists, creates and changes the workspaces the caller
 * is a member of, without requiring a project header. Who may do what is decided by the workspace
 * role of the caller ({@code WorkspaceAccessPolicy}), never by their global role.
 */
@RestController
@RequestMapping("/api/v1/workspaces")
@RequiredArgsConstructor
public class WorkspaceController {
    private final MembershipService memberships;
    private final WorkspaceService workspaces;
    private final ProjectService projects;
    private final WorkspaceUsageService usage;

    @GetMapping
    public ResponseEntity<ApiResponse<List<WorkspaceResponse>>> list(Principal principal) {
        return ResponseEntity.ok(ApiResponse.ok(memberships.workspacesOf(CurrentUser.require(principal).id())));
    }

    /**
     * Platform administrators only: the limits (P11 / 22) are per workspace, so free creation of
     * workspaces would bypass them.
     */
    @PostMapping
    @PreAuthorize(Roles.PLATFORM_ADMIN_ONLY)
    @ResponseStatus(HttpStatus.CREATED)
    public ResponseEntity<ApiResponse<WorkspaceResponse>> create(@Valid @RequestBody CreateWorkspaceRequest request,
                                                                 Principal principal) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(workspaces.create(CurrentUser.require(principal).id(), request)));
    }

    @PatchMapping("/{id}")
    public ResponseEntity<ApiResponse<WorkspaceResponse>> update(@PathVariable long id,
                                                                 @Valid @RequestBody UpdateWorkspaceRequest request,
                                                                 Principal principal) {
        return ResponseEntity.ok(ApiResponse.ok(workspaces.update(CurrentUser.require(principal).id(), id, request)));
    }

    /** Owner only, personal to company, once and for all; there is no way back. */
    @PostMapping("/{id}/convert-to-company")
    public ResponseEntity<ApiResponse<WorkspaceResponse>> convertToCompany(@PathVariable long id, Principal principal) {
        return ResponseEntity.ok(ApiResponse.ok(workspaces.convertToCompany(CurrentUser.require(principal).id(), id)));
    }

    /** Owners and admins: what the workspace holds against its limits (P11 / 22). */
    @GetMapping("/{id}/usage")
    public ResponseEntity<ApiResponse<WorkspaceUsageResponse>> usage(@PathVariable long id, Principal principal) {
        return ResponseEntity.ok(ApiResponse.ok(usage.usageOf(CurrentUser.require(principal).id(), id)));
    }

    @PostMapping("/{id}/projects")
    @ResponseStatus(HttpStatus.CREATED)
    public ResponseEntity<ApiResponse<WorkspaceProjectResponse>> createProject(
            @PathVariable long id, @Valid @RequestBody CreateProjectRequest request, Principal principal) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(projects.create(CurrentUser.require(principal).id(), id, request)));
    }
}
