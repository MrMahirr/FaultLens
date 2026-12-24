"use client";

import { useWorkspacesQuery } from "../api/useWorkspacesQuery";
import { useWorkspacesListContext } from "../providers/ProjectProvider";
import type { Workspace } from "../types/workspace.types";

export interface WorkspaceList {
  workspaces: Workspace[];
  isLoading: boolean;
  isError: boolean;
  refetch: () => void;
}

/**
 * The user's workspaces. Inside a project the list comes from ProjectProvider (one fetch for the
 * whole page, held by the client above the project's own); on account, platform and workspace
 * screens it is fetched here.
 */
export function useWorkspaceList(): WorkspaceList {
  const listContext = useWorkspacesListContext();
  const fallback = useWorkspacesQuery({ enabled: listContext === null });
  if (listContext) return listContext;
  return {
    workspaces: fallback.data ?? [],
    isLoading: fallback.isLoading,
    isError: fallback.isError,
    refetch: () => void fallback.refetch(),
  };
}
