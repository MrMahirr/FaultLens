package com.faultlens.api.workspace;

/** Whether an open invitation can be used; in the other two states sending it again makes it usable. */
public enum InvitationStatus {
    PENDING,
    EXPIRED,
    /** Whoever sent it no longer manages the workspace, so it does not count (any more). */
    INVITER_REMOVED
}
