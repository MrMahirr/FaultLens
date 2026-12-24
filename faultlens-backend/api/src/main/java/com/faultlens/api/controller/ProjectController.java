package com.faultlens.api.controller;

import com.faultlens.api.dto.WorkspaceDtos.UpdateProjectRequest;
import com.faultlens.api.dto.WorkspaceDtos.WorkspaceProjectResponse;
import com.faultlens.api.security.CurrentUser;
import com.faultlens.api.workspace.ProjectService;
import com.faultlens.common.dto.ApiResponse;
import jakarta.validation.Valid;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Manages a project by its id (P11 / 11). Like the workspaces endpoint it works without a project
 * header: the caller's role in the project's workspace decides, and a project that is not theirs
 * does not exist for them.
 */
@RestController
@RequestMapping("/api/v1/projects")
@RequiredArgsConstructor
public class ProjectController {
    private final ProjectService projects;

    @PatchMapping("/{id}")
    public ResponseEntity<ApiResponse<WorkspaceProjectResponse>> update(@PathVariable long id,
                                                                        @Valid @RequestBody UpdateProjectRequest request,
                                                                        Principal principal) {
        return ResponseEntity.ok(ApiResponse.ok(projects.update(CurrentUser.require(principal).id(), id, request)));
    }

    /** The name is a query parameter because a DELETE body is dropped by some proxies. */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public ResponseEntity<Void> delete(@PathVariable long id,
                                       @RequestParam(name = "confirm_name", required = false) String confirmName,
                                       Principal principal) {
        projects.delete(CurrentUser.require(principal).id(), id, confirmName);
        return ResponseEntity.noContent().build();
    }
}
