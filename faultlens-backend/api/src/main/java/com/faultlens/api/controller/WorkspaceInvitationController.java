package com.faultlens.api.controller;

import com.faultlens.api.dto.InvitationDtos.CreateInvitationRequest;
import com.faultlens.api.dto.InvitationDtos.InvitationResponse;
import com.faultlens.api.security.CurrentUser;
import com.faultlens.api.workspace.WorkspaceInvitationService;
import com.faultlens.common.dto.ApiResponse;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The invitations of a workspace, for its owners and admins (P11 / 19), on a path without a project
 * header. Using an invitation is {@link InvitationController}.
 */
@RestController
@RequestMapping("/api/v1/workspaces/{id}/invitations")
@RequiredArgsConstructor
public class WorkspaceInvitationController {
    private final WorkspaceInvitationService service;

    /** The open invitations, including those that have expired or whose inviter no longer manages the workspace. */
    @GetMapping
    public ResponseEntity<ApiResponse<List<InvitationResponse>>> list(@PathVariable long id, Principal principal) {
        return ResponseEntity.ok(ApiResponse.ok(service.list(CurrentUser.require(principal).id(), id)));
    }

    /** Invites an address by e-mail; the answer does not carry the token. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ResponseEntity<ApiResponse<InvitationResponse>> create(
            @PathVariable long id, @Valid @RequestBody CreateInvitationRequest request, Principal principal) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(service.create(CurrentUser.require(principal).id(), id, request)));
    }

    @DeleteMapping("/{invitationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public ResponseEntity<Void> revoke(@PathVariable long id, @PathVariable long invitationId, Principal principal) {
        service.revoke(CurrentUser.require(principal).id(), id, invitationId);
        return ResponseEntity.noContent().build();
    }

    /** Mails the invitation again with a new link; the earlier one stops working. */
    @PostMapping("/{invitationId}/resend")
    public ResponseEntity<ApiResponse<InvitationResponse>> resend(
            @PathVariable long id, @PathVariable long invitationId, Principal principal) {
        return ResponseEntity.ok(ApiResponse.ok(service.resend(CurrentUser.require(principal).id(), id, invitationId)));
    }
}
