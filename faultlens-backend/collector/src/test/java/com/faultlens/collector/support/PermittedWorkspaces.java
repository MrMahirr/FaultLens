package com.faultlens.collector.support;

import com.faultlens.common.tenant.HostSourcePermissions;
import java.util.Set;

/** A fixed set of workspaces that may use host sources. */
public record PermittedWorkspaces(Set<Long> permittedWorkspaceIds) implements HostSourcePermissions {
    public static PermittedWorkspaces none() {
        return new PermittedWorkspaces(Set.of());
    }

    public static PermittedWorkspaces of(Long... workspaceIds) {
        return new PermittedWorkspaces(Set.of(workspaceIds));
    }

    @Override
    public boolean allowed(Long workspaceId) {
        return workspaceId != null && permittedWorkspaceIds.contains(workspaceId);
    }
}
