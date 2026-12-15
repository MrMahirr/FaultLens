package com.faultlens.api.controller;

import com.faultlens.api.dto.WorkspaceDtos.WorkspaceResponse;
import com.faultlens.api.security.CurrentUser;
import com.faultlens.api.workspace.MembershipService;
import com.faultlens.common.dto.ApiResponse;
import java.security.Principal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * User-scoped workspaces endpoint (P11 / 10): lists the workspaces and projects the caller is a
 * member of without requiring a project header.
 */
@RestController
@RequestMapping("/api/v1/workspaces")
@RequiredArgsConstructor
public class WorkspaceController {
    private final MembershipService memberships;

    @GetMapping
    public ResponseEntity<ApiResponse<List<WorkspaceResponse>>> list(Principal principal) {
        return ResponseEntity.ok(ApiResponse.ok(memberships.workspacesOf(CurrentUser.require(principal).id())));
    }
}
