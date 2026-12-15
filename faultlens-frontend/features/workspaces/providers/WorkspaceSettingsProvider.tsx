"use client";

import { createContext, useContext, type ReactNode } from "react";
import { useTranslations } from "next-intl";
import { ErrorState } from "@/shared/components/feedback/ErrorState";
import { useWorkspaceList } from "../hooks/useWorkspaceList";
import { ProjectNotFound } from "../components/ProjectNotFound";
import type { Workspace } from "../types/workspace.types";

const WorkspaceSettingsContext = createContext<Workspace | null>(null);

/** The workspace whose settings are open (inside WorkspaceSettingsProvider). */
export function useSettingsWorkspace(): Workspace {
  const workspace = useContext(WorkspaceSettingsContext);
  if (!workspace)
    throw new Error("useSettingsWorkspace must be used inside WorkspaceSettingsProvider");
  return workspace;
}

/**
 * Resolves `/w/{workspace}/settings` to a workspace of the user. A slug that does not exist and
 * one the user is not in look the same (the not-found screen), like project addresses do.
 */
export function WorkspaceSettingsProvider({
  workspaceSlug,
  children,
}: {
  workspaceSlug: string;
  children: ReactNode;
}) {
  const t = useTranslations("workspaces");
  const tCommon = useTranslations("common");
  const { workspaces, isLoading, isError, refetch } = useWorkspaceList();

  if (isLoading) {
    return (
      <div className="stack gap-4" role="status" aria-busy="true">
        <span className="sr">{tCommon("loading")}</span>
        <div className="skel h-8 w-56" aria-hidden="true" />
        <div className="skel h-48" aria-hidden="true" />
      </div>
    );
  }

  if (isError && workspaces.length === 0) {
    return (
      <ErrorState
        title={t("loadErrorTitle")}
        description={t("loadErrorDescription")}
        onRetry={refetch}
      />
    );
  }

  const workspace = workspaces.find((candidate) => candidate.slug === workspaceSlug);
  if (!workspace) return <ProjectNotFound workspaces={workspaces} />;

  return (
    <WorkspaceSettingsContext.Provider value={workspace}>
      {children}
    </WorkspaceSettingsContext.Provider>
  );
}
