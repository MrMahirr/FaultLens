package com.faultlens.common.tenant;

import java.util.Set;

/**
 * Which workspaces may read the server's own resources and its internal network through a log source
 * ({@code workspaces.allow_host_sources}, P11 / 21). Off for every workspace somebody creates; only
 * the operator of the installation switches it on, in the database.
 *
 * <p>Both methods throw when the permission cannot be read. A caller must then not start anything.
 */
public interface HostSourcePermissions {
    String CODE_SOURCE_TYPE_NOT_ALLOWED = "SOURCE_TYPE_NOT_ALLOWED";

    /** False for a workspace that is unknown ({@code null} too) or deleted. */
    boolean allowed(Long workspaceId);

    /** All workspaces with the permission, for a caller that looks at the sources of many of them. */
    Set<Long> permittedWorkspaceIds();
}
