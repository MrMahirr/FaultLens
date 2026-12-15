import type { WorkspaceRole } from "../types/workspace.types";

/**
 * Whether the role manages the workspace's settings and projects (OWNER, ADMIN). Only a hint
 * for the UI: the API refuses everyone else (403 for a member, 404 for a stranger).
 */
export function canManageWorkspace(role: WorkspaceRole | undefined): boolean {
  return role === "OWNER" || role === "ADMIN";
}
