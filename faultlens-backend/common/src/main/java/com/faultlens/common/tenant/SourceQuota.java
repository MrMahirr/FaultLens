package com.faultlens.common.tenant;

/**
 * The limit of log sources per workspace (P11 / 22). The collector does not know the limits; the api
 * module implements this.
 */
public interface SourceQuota {
    /**
     * Throws {@code 409 QUOTA_EXCEEDED} when the workspace has no room for one more source. Must run in
     * the caller's transaction, before {@link ProjectLiveness#requireLive}: it takes the workspace's row
     * lock, which the lock of {@code requireLive} must not precede, and holds it until that transaction ends.
     */
    void requireRoom(long workspaceId);
}
