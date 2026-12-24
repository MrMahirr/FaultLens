package com.faultlens.common.tenant;

/** The tenant coordinates associated with the current unit of work. */
public record TenantScope(Long workspaceId, Long projectId, boolean system) {
}
