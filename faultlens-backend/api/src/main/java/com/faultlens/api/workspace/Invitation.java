package com.faultlens.api.workspace;

import com.faultlens.api.dto.WorkspaceMemberDtos.ProjectRoleAssignment;
import com.faultlens.common.exception.FaultLensException;
import java.time.Instant;
import java.util.List;

/**
 * An invitation to a live workspace (P11 / 19) and the rules of when it counts. {@code inviterManages}:
 * the inviter is an owner or admin of the workspace right now; somebody who was removed or demoted must
 * not have left a way back in.
 */
record Invitation(long id, long workspaceId, String workspaceName, WorkspaceType workspaceType, String email,
                  WorkspaceRole role, List<ProjectRoleAssignment> projectRoles, String locale, String inviterUsername,
                  boolean inviterManages, Instant createdAt, Instant expiresAt, Long acceptedBy, boolean revoked) {
    boolean isOpen() {
        return acceptedBy == null && !revoked;
    }

    boolean isExpired(Instant now) {
        return !expiresAt.isAfter(now);
    }

    boolean wasAcceptedBy(long userId) {
        return acceptedBy != null && acceptedBy == userId;
    }

    InvitationStatus status(Instant now) {
        if (!inviterManages) {
            return InvitationStatus.INVITER_REMOVED;
        }
        return isExpired(now) ? InvitationStatus.EXPIRED : InvitationStatus.PENDING;
    }

    /**
     * Refuses an invitation that cannot be accepted (any more).
     *
     * @throws FaultLensException {@code 400 INVALID_TOKEN} when it was accepted or revoked or its inviter
     *     does not manage the workspace, {@code 400 TOKEN_EXPIRED} when only its time is over
     */
    Invitation requireUsable(Instant now) {
        if (!isOpen() || !inviterManages) {
            throw invalidToken();
        }
        if (isExpired(now)) {
            throw new FaultLensException("The invitation has expired", "TOKEN_EXPIRED");
        }
        return this;
    }

    /** One answer for every token that does not count, so it does not tell why. */
    static FaultLensException invalidToken() {
        return new FaultLensException("The invitation is invalid or has already been used", "INVALID_TOKEN");
    }
}
