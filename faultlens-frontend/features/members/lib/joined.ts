import { buildProjectPath } from "@/features/workspaces/hooks/projectPath";
import type { Workspace, WorkspaceType } from "@/features/workspaces/types/workspace.types";
import type { InvitationPreview } from "../types/member.types";

/**
 * The workspace a new account joined by registering: the one the invitation named. A new account
 * belongs to nothing else (an invited member has no workspace of their own), so a name that does not
 * match still leaves the first one as the answer.
 */
export function findJoinedWorkspace(
  workspaces: Workspace[],
  preview: InvitationPreview,
): Workspace | null {
  return (
    workspaces.find(
      (workspace) =>
        workspace.name === preview.workspaceName && workspace.type === preview.workspaceType,
    ) ??
    workspaces[0] ??
    null
  );
}

/**
 * The one workspace with this name and type, or null when none or several match: names are not
 * unique, so a link must not guess between two (the caller then goes somewhere neutral).
 */
export function findUniqueWorkspace(
  workspaces: Workspace[],
  name: string,
  type: WorkspaceType,
): Workspace | null {
  const matches = workspaces.filter(
    (workspace) => workspace.name === name && workspace.type === type,
  );
  return matches.length === 1 ? matches[0] : null;
}

/**
 * Where a new member lands: the first project they can open, else the workspace's own page, which
 * explains that project access has to come from an administrator (no error, no redirect loop).
 */
export function joinedWorkspacePath(workspace: Workspace): string {
  const project = workspace.projects[0];
  return project
    ? buildProjectPath(workspace.slug, project.slug, "/dashboard")
    : `/w/${encodeURIComponent(workspace.slug)}`;
}
