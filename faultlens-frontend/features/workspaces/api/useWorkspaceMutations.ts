"use client";

import { useMutation, type QueryClient } from "@tanstack/react-query";
import { useRouter } from "next/navigation";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { useUserId } from "@/features/auth/hooks/useUserId";
import { forgetWorkspaceData } from "@/features/members/api/useMembers";
import { useDateFormat } from "@/shared/hooks/useDateFormat";
import { clearLastUsedProject, getLastUsedProject } from "../hooks/lastProject";
import { useWorkspaceRestoreDays } from "../hooks/useWorkspaceRestoreDays";
import { destinationWithoutWorkspace } from "../lib/defaults";
import { useWorkspaceQueryClient } from "../providers/ProjectProvider";
import type {
  CreateProjectInput,
  CreateWorkspaceInput,
  UpdateProjectInput,
  UpdateWorkspaceInput,
  Workspace,
} from "../types/workspace.types";
import { ProjectApi, WorkspaceApi } from "./workspaceApi";
import { workspaceKeys } from "./useWorkspacesQuery";

/**
 * Navigates away from a workspace that is no longer accessible (deleted, already removed, or
 * access revoked), clears any remembered project in it, drops its cached member/invitation/usage
 * queries, and invalidates workspace caches.
 */
export async function leaveInaccessibleWorkspace(
  client: QueryClient,
  router: Pick<ReturnType<typeof useRouter>, "replace">,
  userId: string | null,
  workspace: Pick<Workspace, "id" | "slug">,
): Promise<void> {
  const known = client.getQueryData<Workspace[]>(workspaceKeys.list(userId ?? "")) ?? [];
  const target = destinationWithoutWorkspace(known, workspace.id);
  router.replace(target);
  if (getLastUsedProject()?.workspaceSlug === workspace.slug) {
    clearLastUsedProject();
  }
  forgetWorkspaceData(client, userId, workspace.id);
  if (userId !== null) {
    client.removeQueries({ queryKey: workspaceKeys.usage(userId, workspace.id) });
  }
  await client.invalidateQueries({ queryKey: workspaceKeys.all });
}

/**
 * Writes to workspaces and projects. They all run on the query client that owns the workspace
 * list (see useWorkspaceQueryClient) and refresh it on success; the caller turns an error into
 * a field message (a taken slug, a wrong confirmation) or a toast.
 */
interface WorkspaceWriteOptions {
  /** Skip the default success toast (e.g. when a compound flow shows its own). */
  silent?: boolean;
}

function useWorkspaceWrite<TVariables, TResult>(
  mutationFn: (variables: TVariables) => Promise<TResult>,
  successKey:
    "workspaceCreated" | "workspaceSaved" | "projectCreated" | "projectSaved" | "projectDeleted",
  options?: WorkspaceWriteOptions,
) {
  const client = useWorkspaceQueryClient();
  const t = useTranslations("workspaces.toast");
  return useMutation(
    {
      mutationFn,
      onSuccess: async () => {
        await client.invalidateQueries({ queryKey: workspaceKeys.all });
        if (!options?.silent) toast.success(t(successKey));
      },
    },
    client,
  );
}

export const useCreateWorkspaceMutation = (options?: WorkspaceWriteOptions) =>
  useWorkspaceWrite(
    (input: CreateWorkspaceInput) => WorkspaceApi.create(input),
    "workspaceCreated",
    options,
  );

export const useUpdateWorkspaceMutation = (options?: WorkspaceWriteOptions) =>
  useWorkspaceWrite(
    ({ id, input }: { id: number; input: UpdateWorkspaceInput }) => WorkspaceApi.update(id, input),
    "workspaceSaved",
    options,
  );

/**
 * Soft-deletes a company workspace (OWNER only). Navigates to another accessible workspace before
 * invalidating the list so the current settings page does not flash "not found", clears any
 * remembered project in the deleted workspace, refreshes workspace caches, and shows a toast with
 * the server-recorded purge date (falling back to the configured restore window in days).
 */
export const useDeleteWorkspaceMutation = (options?: WorkspaceWriteOptions) => {
  const client = useWorkspaceQueryClient();
  const router = useRouter();
  const userId = useUserId();
  const t = useTranslations("workspaces.toast");
  const dates = useDateFormat();
  const restoreDays = useWorkspaceRestoreDays();

  return useMutation(
    {
      mutationFn: ({ workspace, confirmName }: { workspace: Workspace; confirmName: string }) =>
        WorkspaceApi.remove(workspace.id, confirmName),
      onSuccess: async (_result, { workspace }) => {
        await leaveInaccessibleWorkspace(client, router, userId, workspace);
        if (!options?.silent) {
          let purgeAfter: string | null = null;
          if (userId !== null) {
            try {
              const deletedList = await client.fetchQuery({
                queryKey: workspaceKeys.deleted(userId),
                queryFn: WorkspaceApi.listDeleted,
              });
              purgeAfter = deletedList.find((w) => w.id === workspace.id)?.purgeAfter ?? null;
            } catch {
              // Fall back to the configured restore window in days when the deleted list fails.
            }
          }
          toast.success(
            purgeAfter
              ? t("workspaceDeletedUntil", { name: workspace.name, date: dates.date(purgeAfter) })
              : t("workspaceDeleted", { name: workspace.name, days: restoreDays }),
          );
        }
      },
    },
    client,
  );
};

/**
 * Restores a soft-deleted workspace within its 30-day grace period (OWNER only).
 * Refreshes both live and deleted workspace lists on success.
 */
export const useRestoreWorkspaceMutation = () => {
  const client = useWorkspaceQueryClient();
  return useMutation(
    {
      mutationFn: (id: number) => WorkspaceApi.restore(id),
      onSuccess: async () => {
        await client.invalidateQueries({ queryKey: workspaceKeys.all });
      },
    },
    client,
  );
};

export const useCreateProjectMutation = (options?: WorkspaceWriteOptions) =>
  useWorkspaceWrite(
    ({ workspaceId, input }: { workspaceId: number; input: CreateProjectInput }) =>
      WorkspaceApi.createProject(workspaceId, input),
    "projectCreated",
    options,
  );

export const useUpdateProjectMutation = (options?: WorkspaceWriteOptions) =>
  useWorkspaceWrite(
    ({ id, input }: { id: number; input: UpdateProjectInput }) => ProjectApi.update(id, input),
    "projectSaved",
    options,
  );

export const useDeleteProjectMutation = (options?: WorkspaceWriteOptions) =>
  useWorkspaceWrite(
    ({ id, confirmName }: { id: number; confirmName: string }) =>
      ProjectApi.remove(id, confirmName),
    "projectDeleted",
    options,
  );
