"use client";

import { useMutation } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { useWorkspaceQueryClient } from "../providers/ProjectProvider";
import type {
  CreateProjectInput,
  CreateWorkspaceInput,
  UpdateProjectInput,
  UpdateWorkspaceInput,
} from "../types/workspace.types";
import { ProjectApi, WorkspaceApi } from "./workspaceApi";
import { workspaceKeys } from "./useWorkspacesQuery";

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
