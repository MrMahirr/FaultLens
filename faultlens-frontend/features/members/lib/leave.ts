import { resolveRedirectProject } from "@/features/workspaces/hooks/lastProject";
import { buildProjectPath } from "@/features/workspaces/hooks/projectPath";
import type { Workspace } from "@/features/workspaces/types/workspace.types";

/**
 * Where to go after leaving a workspace: a project of another workspace (the one last used if it
 * still counts), else another workspace's home (it explains a missing project access), else the
 * account page, which is always there.
 */
export function destinationAfterLeaving(workspaces: Workspace[], leftId: number): string {
  const remaining = workspaces.filter((workspace) => workspace.id !== leftId);
  const project = resolveRedirectProject(remaining);
  if (project) return buildProjectPath(project.workspaceSlug, project.projectSlug, "/dashboard");
  const other = remaining[0];
  return other ? `/w/${encodeURIComponent(other.slug)}` : "/account";
}
