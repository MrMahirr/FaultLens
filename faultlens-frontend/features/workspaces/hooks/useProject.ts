"use client";

import { useCallback } from "react";
import {
  useOptionalProject,
  useProject,
  useWorkspacesListContext,
  type ProjectContextValue,
} from "../providers/ProjectProvider";
import { getLastUsedProject } from "./lastProject";
import {
  buildProjectPath,
  projectPath,
  safeDecodeURIComponent,
  stripProjectPrefix,
} from "./projectPath";

/**
 * Reactive project-path builder for React components.
 * Inside a ProjectProvider, prefixes with the active `/w/{workspace}/p/{project}`.
 * Outside (e.g. /settings), uses the tab's last used project if known, otherwise falls back
 * to the unprefixed path (which LegacyProjectRedirect resolves).
 */
export function useProjectPath(): (path: string) => string {
  const active = useOptionalProject();

  return useCallback(
    (path: string) => {
      if (active) {
        return buildProjectPath(active.workspace.slug, active.project.slug, path);
      }
      const last = getLastUsedProject();
      if (last) {
        return buildProjectPath(last.workspaceSlug, last.projectSlug, path);
      }
      return projectPath(path, null);
    },
    [active],
  );
}

export {
  useProject,
  useOptionalProject,
  useWorkspacesListContext,
  projectPath,
  buildProjectPath,
  safeDecodeURIComponent,
  stripProjectPrefix,
  type ProjectContextValue,
};
