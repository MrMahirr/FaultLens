import { apiClient } from "@/shared/api/client";
import { Endpoints } from "@/shared/api/endpoints";
import { HttpMethod } from "@/shared/api/methods";
import type { ApiResponse } from "@/shared/types/api.types";
import type {
  CreateProjectInput,
  CreateWorkspaceInput,
  DeletedWorkspace,
  UpdateProjectInput,
  UpdateWorkspaceInput,
  Workspace,
  WorkspaceProject,
  WorkspaceUsage,
} from "../types/workspace.types";

/**
 * Workspaces & projects of the authenticated user (user-scoped, no project header). Creating and
 * changing them takes a workspace OWNER or ADMIN; the API answers 404 to everyone else.
 */
export const WorkspaceApi = {
  list: async (): Promise<Workspace[]> => {
    const response = await apiClient<ApiResponse<Workspace[]>>({
      method: HttpMethod.GET,
      url: Endpoints.WORKSPACES.LIST,
    });
    return response.data.data;
  },

  listDeleted: async (): Promise<DeletedWorkspace[]> => {
    const response = await apiClient<ApiResponse<DeletedWorkspace[]>>({
      method: HttpMethod.GET,
      url: Endpoints.WORKSPACES.DELETED,
    });
    return response.data.data;
  },

  create: async (input: CreateWorkspaceInput): Promise<Workspace> => {
    const response = await apiClient<ApiResponse<Workspace>>({
      method: HttpMethod.POST,
      url: Endpoints.WORKSPACES.LIST,
      data: input,
    });
    return response.data.data;
  },

  update: async (id: number, input: UpdateWorkspaceInput): Promise<Workspace> => {
    const response = await apiClient<ApiResponse<Workspace>>({
      method: HttpMethod.PATCH,
      url: Endpoints.WORKSPACES.DETAIL(id),
      data: input,
    });
    return response.data.data;
  },

  /** Soft-deletes a company workspace; the owner must type the workspace name back. */
  remove: async (id: number, confirmName: string): Promise<void> => {
    await apiClient({
      method: HttpMethod.DELETE,
      url: Endpoints.WORKSPACES.DETAIL(id),
      params: { confirm_name: confirmName },
    });
  },

  /** Restores a soft-deleted workspace within its 30-day grace period; sources stay disabled. */
  restore: async (id: number): Promise<Workspace> => {
    const response = await apiClient<ApiResponse<Workspace>>({
      method: HttpMethod.POST,
      url: Endpoints.WORKSPACES.RESTORE(id),
    });
    return response.data.data;
  },

  usage: async (id: number): Promise<WorkspaceUsage> => {
    const response = await apiClient<ApiResponse<WorkspaceUsage>>({
      method: HttpMethod.GET,
      url: Endpoints.WORKSPACES.USAGE(id),
    });
    return response.data.data;
  },

  createProject: async (
    workspaceId: number,
    input: CreateProjectInput,
  ): Promise<WorkspaceProject> => {
    const response = await apiClient<ApiResponse<WorkspaceProject>>({
      method: HttpMethod.POST,
      url: Endpoints.WORKSPACES.PROJECTS(workspaceId),
      data: input,
    });
    return response.data.data;
  },
};

export const ProjectApi = {
  update: async (id: number, input: UpdateProjectInput): Promise<WorkspaceProject> => {
    const response = await apiClient<ApiResponse<WorkspaceProject>>({
      method: HttpMethod.PATCH,
      url: Endpoints.PROJECTS.DETAIL(id),
      data: input,
    });
    return response.data.data;
  },

  /** The project's name must be sent back: the API refuses a delete the user did not spell out. */
  remove: async (id: number, confirmName: string): Promise<void> => {
    await apiClient({
      method: HttpMethod.DELETE,
      url: Endpoints.PROJECTS.DETAIL(id),
      params: { confirm_name: confirmName },
    });
  },
};
