import { resolveRedirectProject } from "../hooks/lastProject";
import { buildProjectPath } from "../hooks/projectPath";
import type { Workspace, WorkspaceProject } from "../types/workspace.types";

/**
 * Seeded installation defaults (mirrors backend `DefaultWorkspaceMembership`).
 * The backend refuses deleting either one (409 DEFAULT_WORKSPACE_PROTECTED / DEFAULT_PROJECT);
 * the UI uses these constants to hide/disable the control up front while still handling 409.
 */
export const DEFAULT_WORKSPACE_ID = 1;
export const DEFAULT_PROJECT_ID = 1;

/** Grace period in days before a soft-deleted workspace is permanently purged (backend default: 30). */
export const WORKSPACE_RESTORE_WINDOW_DAYS = 30;

/**
 * Only the OWNER of a non-default COMPANY workspace may delete it. Personal workspaces are removed
 * with account deletion; the default workspace (id 1) can never be deleted.
 */
export function canDeleteWorkspace(workspace: Pick<Workspace, "id" | "type" | "role">): boolean {
  return (
    workspace.role === "OWNER" &&
    workspace.type === "COMPANY" &&
    workspace.id !== DEFAULT_WORKSPACE_ID
  );
}

/** Whether the project is the installation's default project (id 1), which cannot be deleted. */
export function isDefaultProject(project: Pick<WorkspaceProject, "id">): boolean {
  return project.id === DEFAULT_PROJECT_ID;
}

/**
 * Picks where to navigate once a workspace is no longer accessible (deleted or left):
 * another workspace's last-used or first accessible project, else another workspace's home,
 * else `/account`.
 */
export function destinationWithoutWorkspace(workspaces: Workspace[], removedId: number): string {
  const remaining = workspaces.filter((workspace) => workspace.id !== removedId);
  const project = resolveRedirectProject(remaining);
  if (project) return buildProjectPath(project.workspaceSlug, project.projectSlug, "/dashboard");
  const other = remaining[0];
  return other ? `/w/${encodeURIComponent(other.slug)}` : "/account";
}
