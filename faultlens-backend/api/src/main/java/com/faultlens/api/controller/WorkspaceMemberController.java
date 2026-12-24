package com.faultlens.api.controller;

import com.faultlens.api.dto.WorkspaceMemberDtos.CreateStaffRequest;
import com.faultlens.api.dto.WorkspaceMemberDtos.ResetMemberPasswordRequest;
import com.faultlens.api.dto.WorkspaceMemberDtos.TransferOwnershipRequest;
import com.faultlens.api.dto.WorkspaceMemberDtos.UpdateMemberRequest;
import com.faultlens.api.dto.WorkspaceMemberDtos.WorkspaceMemberResponse;
import com.faultlens.api.security.CurrentUser;
import com.faultlens.api.workspace.WorkspaceMemberService;
import com.faultlens.common.dto.ApiResponse;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Members and staff accounts of a workspace (P11 / 18), on a path without a project header. Who may do
 * what is decided by the caller's role in the workspace ({@link WorkspaceMemberService}), never by
 * their global role: a platform administrator is nobody in a workspace they do not belong to.
 */
@RestController
@RequestMapping("/api/v1/workspaces/{id}")
@RequiredArgsConstructor
public class WorkspaceMemberController {
    private final WorkspaceMemberService service;

    @GetMapping("/members")
    public ResponseEntity<ApiResponse<List<WorkspaceMemberResponse>>> list(@PathVariable long id, Principal principal) {
        return ResponseEntity.ok(ApiResponse.ok(service.list(CurrentUser.require(principal).id(), id)));
    }

    /** A staff account of a company workspace; it must replace the temporary password at its first sign-in. */
    @PostMapping("/staff")
    @ResponseStatus(HttpStatus.CREATED)
    public ResponseEntity<ApiResponse<WorkspaceMemberResponse>> createStaff(
            @PathVariable long id, @Valid @RequestBody CreateStaffRequest request, Principal principal) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(service.createStaff(CurrentUser.require(principal).id(), id, request)));
    }

    @PatchMapping("/members/{userId}")
    public ResponseEntity<ApiResponse<WorkspaceMemberResponse>> update(
            @PathVariable long id, @PathVariable long userId, @Valid @RequestBody UpdateMemberRequest request,
            Principal principal) {
        return ResponseEntity.ok(ApiResponse.ok(service.update(CurrentUser.require(principal).id(), id, userId, request)));
    }

    /** Removes a member (a staff account of this workspace is closed); one's own id leaves the workspace. */
    @DeleteMapping("/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public ResponseEntity<Void> remove(@PathVariable long id, @PathVariable long userId, Principal principal) {
        service.remove(CurrentUser.require(principal).id(), id, userId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/members/{userId}/reset-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public ResponseEntity<Void> resetPassword(@PathVariable long id, @PathVariable long userId,
                                              @Valid @RequestBody ResetMemberPasswordRequest request,
                                              Principal principal) {
        service.resetPassword(CurrentUser.require(principal).id(), id, userId, request.temporaryPassword());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/transfer-ownership")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public ResponseEntity<Void> transferOwnership(@PathVariable long id,
                                                  @Valid @RequestBody TransferOwnershipRequest request,
                                                  Principal principal) {
        service.transferOwnership(CurrentUser.require(principal).id(), id, request.userId());
        return ResponseEntity.noContent().build();
    }
}
