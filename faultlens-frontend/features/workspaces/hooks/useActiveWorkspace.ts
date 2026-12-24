"use client";

import { useOptionalProject } from "../providers/ProjectProvider";
import { useActiveWorkspaceSlug } from "./useActiveWorkspaceSlug";
import { useWorkspaceList } from "./useWorkspaceList";
import type { Workspace } from "../types/workspace.types";

/**
 * The workspace the user is working in (see useActiveWorkspaceSlug), with its role and projects.
 * Null while the list loads or when there is none.
 */
export function useActiveWorkspace(): Workspace | null {
  const active = useOptionalProject();
  const slug = useActiveWorkspaceSlug();
  const { workspaces } = useWorkspaceList();
  if (active) return active.workspace;
  return (slug && workspaces.find((workspace) => workspace.slug === slug)) || null;
}
