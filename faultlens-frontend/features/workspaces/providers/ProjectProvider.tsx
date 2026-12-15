"use client";

import { createContext, useContext, useLayoutEffect, useMemo, type ReactNode } from "react";
import { useQueryClient, type QueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { QueryProvider } from "@/shared/components/providers/QueryProvider";
import { clearActiveProjectIdIf, setActiveProjectId } from "@/shared/api/client";
import { ErrorState } from "@/shared/components/feedback/ErrorState";
import { useWorkspacesQuery } from "../api/useWorkspacesQuery";
import { useUserId } from "@/features/auth/hooks/useUserId";
import { setLastUsedProject } from "../hooks/lastProject";
import { pushRecentProject } from "../lib/recentProjects";
import { ProjectNotFound } from "../components/ProjectNotFound";
import type { ProjectRole, Workspace, WorkspaceProject } from "../types/workspace.types";

/* ── Contexts ──────────────────────────────────────────────── */

export interface ProjectContextValue {
  workspace: Workspace;
  project: WorkspaceProject;
  role: ProjectRole;
}

export interface WorkspacesListContextValue {
  workspaces: Workspace[];
  isLoading: boolean;
  isError: boolean;
  refetch: () => void;
}

const ProjectContext = createContext<ProjectContextValue | null>(null);
/** The query client above the project's own one: it holds the workspace list. */
const WorkspaceClientContext = createContext<QueryClient | null>(null);
const WorkspacesListContext = createContext<WorkspacesListContextValue | null>(null);

export function useProject(): ProjectContextValue {
  const value = useContext(ProjectContext);
  if (!value) {
    throw new Error("useProject must be used inside a ProjectProvider");
  }
  return value;
}

export function useOptionalProject(): ProjectContextValue | null {
  return useContext(ProjectContext);
}

export function useWorkspacesListContext(): WorkspacesListContextValue | null {
  return useContext(WorkspacesListContext);
}

/**
 * The query client that holds the workspace list. Inside a project that is not the project's own
 * client (which a project switch throws away), so workspace and project changes made from the
 * switchers go through this one and refresh the list everybody reads.
 */
export function useWorkspaceQueryClient(): QueryClient {
  const own = useQueryClient();
  return useContext(WorkspaceClientContext) ?? own;
}

/* ── Header Synchronization ────────────────────────────────── */

/**
 * Mounted as the first sibling before project-scoped children so its layout effect runs
 * before any child layout effect or TanStack Query fetch, guaranteeing every request carries
 * the active project's X-FaultLens-Project header.
 */
function ProjectContextSync({
  projectId,
  workspaceSlug,
  projectSlug,
  userId,
}: {
  projectId: number;
  workspaceSlug: string;
  projectSlug: string;
  userId: string | null;
}) {
  useLayoutEffect(() => {
    const location = { workspaceSlug, projectSlug };
    setActiveProjectId(projectId);
    setLastUsedProject(location);
    pushRecentProject(userId, location);

    return () => {
      clearActiveProjectIdIf(projectId);
      // Toasts of this project carry actions (undo) that must not fire in the next one.
      toast.dismiss();
    };
  }, [projectId, workspaceSlug, projectSlug, userId]);

  return null;
}

/* ── Provider ──────────────────────────────────────────────── */

interface ProjectProviderProps {
  workspaceSlug: string;
  projectSlug: string;
  children: ReactNode;
  /** Optional wrapper rendered around the loading/error/not-found states (e.g. AppShell chrome). */
  renderFallback?: (content: ReactNode) => ReactNode;
}

export function ProjectProvider({
  workspaceSlug,
  projectSlug,
  children,
  renderFallback,
}: ProjectProviderProps) {
  const t = useTranslations("workspaces");
  const workspaceClient = useQueryClient();
  const userId = useUserId();
  const { data: workspaces, isLoading, isError, refetch } = useWorkspacesQuery();

  const resolved = useMemo<ProjectContextValue | null>(() => {
    if (!workspaces) return null;
    const workspace = workspaces.find((w) => w.slug === workspaceSlug);
    if (!workspace) return null;
    const project = workspace.projects.find((p) => p.slug === projectSlug);
    if (!project) return null;
    return { workspace, project, role: project.role };
  }, [workspaces, workspaceSlug, projectSlug]);

  const listValue = useMemo<WorkspacesListContextValue>(
    () => ({
      workspaces: workspaces ?? [],
      isLoading,
      isError,
      refetch: () => {
        void refetch();
      },
    }),
    [workspaces, isLoading, isError, refetch],
  );

  const wrap = (content: ReactNode) => (renderFallback ? renderFallback(content) : content);

  if (isLoading) {
    return (
      <WorkspacesListContext.Provider value={listValue}>
        {wrap(
          <div className="min-h-[60vh] flex items-center justify-center" role="status">
            <span className="spinner w-6 h-6 text-text-muted" aria-hidden="true" />
            <span className="sr">{t("loading")}</span>
          </div>,
        )}
      </WorkspacesListContext.Provider>
    );
  }

  // A failed background refetch keeps the list we already have: tearing the project down for it
  // would throw the user's page away over a transient network error.
  if (isError && !workspaces) {
    return (
      <WorkspacesListContext.Provider value={listValue}>
        {wrap(
          <div className="min-h-[60vh] grid place-items-center p-6">
            <ErrorState
              title={t("loadErrorTitle")}
              description={t("loadErrorDescription")}
              onRetry={() => void refetch()}
            />
          </div>,
        )}
      </WorkspacesListContext.Provider>
    );
  }

  if (!resolved) {
    return (
      <WorkspacesListContext.Provider value={listValue}>
        {wrap(<ProjectNotFound workspaces={workspaces} />)}
      </WorkspacesListContext.Provider>
    );
  }

  return (
    <WorkspacesListContext.Provider value={listValue}>
      <WorkspaceClientContext.Provider value={workspaceClient}>
        <ProjectContext.Provider value={resolved}>
          <ProjectContextSync
            key={resolved.project.id}
            projectId={resolved.project.id}
            workspaceSlug={resolved.workspace.slug}
            projectSlug={resolved.project.slug}
            userId={userId}
          />
          <QueryProvider projectId={resolved.project.id}>{children}</QueryProvider>
        </ProjectContext.Provider>
      </WorkspaceClientContext.Provider>
    </WorkspacesListContext.Provider>
  );
}
