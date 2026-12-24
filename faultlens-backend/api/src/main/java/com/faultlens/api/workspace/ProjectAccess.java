package com.faultlens.api.workspace;

/** A user's effective access to one project; {@code role} is ADMIN, EDITOR or VIEWER. */
public record ProjectAccess(long workspaceId, long projectId, String role) {
}
