package com.faultlens.api.account;

import com.faultlens.common.exception.ConflictException;
import com.faultlens.api.dto.ErrorEnvelope.WorkspaceRef;
import java.util.List;
import lombok.Getter;

/**
 * Raised when a user attempts to delete their account while they are the sole OWNER of one or more
 * workspaces that have other members. Lists those workspaces (slug and name) in the error.
 */
@Getter
public class OwnershipTransferRequiredException extends ConflictException {
    private final List<WorkspaceRef> workspaces;

    public OwnershipTransferRequiredException(List<WorkspaceRef> workspaces) {
        super(
                "Transfer workspace ownership before deleting your account: "
                        + String.join(", ", workspaces.stream().map(WorkspaceRef::slug).toList()),
                "OWNERSHIP_TRANSFER_REQUIRED");
        this.workspaces = List.copyOf(workspaces);
    }
}
