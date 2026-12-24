"use client";

import { useState } from "react";
import type { WorkspaceProject } from "@/features/workspaces/types/workspace.types";
import { withoutVanishedProjects } from "../lib/projectAccess";
import type { ProjectRoleAssignment } from "../types/member.types";

/**
 * The project access chosen in a form, kept in step with the workspace's projects while the form is
 * open. A project that was in the list when the form opened (or later) and has since disappeared
 * (deleted; the list reloads after PROJECT_NOT_FOUND or any other refresh) drops out of the choice,
 * in the editor and in what is sent. A role in a project this form never saw in the list stays: the
 * member list can be newer than the workspace list, and the API replaces every role, so leaving it
 * out would silently remove access. Derived, not synced by an effect, so there is nothing to loop on.
 *
 * - `keepLive` applies the same rule to another list (the baseline of an edit's "changed" check).
 * - `hiddenAccess` is true while a role belongs to a project the list does not show.
 */
export function useProjectRoleSelection(
  projects: readonly WorkspaceProject[],
  initial: readonly ProjectRoleAssignment[] = [],
) {
  const [chosen, setChosen] = useState<readonly ProjectRoleAssignment[]>(initial);
  const [seen, setSeen] = useState<ReadonlySet<number>>(() => new Set(projects.map((p) => p.id)));
  if (projects.some((project) => !seen.has(project.id))) {
    // Adjusting state during render (React's pattern for derived state): the new ids are noted at once.
    setSeen(new Set([...seen, ...projects.map((project) => project.id)]));
  }

  const keepLive = (roles: readonly ProjectRoleAssignment[]) =>
    withoutVanishedProjects(roles, projects, seen);
  const projectRoles = keepLive(chosen);
  const live = new Set(projects.map((project) => project.id));
  const hiddenAccess = projectRoles.some((entry) => !live.has(entry.projectId));
  return { projectRoles, setProjectRoles: setChosen, keepLive, hiddenAccess };
}
