import { apiClient } from "@/shared/api/client";
import { Endpoints } from "@/shared/api/endpoints";
import { HttpMethod } from "@/shared/api/methods";
import type { ApiResponse } from "@/shared/types/api.types";
import type { Workspace } from "../types/workspace.types";

/**
 * Workspaces & projects accessible to the authenticated user (user-scoped, no project header).
 */
export const WorkspaceApi = {
  list: async (): Promise<Workspace[]> => {
    const response = await apiClient<ApiResponse<Workspace[]>>({
      method: HttpMethod.GET,
      url: Endpoints.WORKSPACES.LIST,
    });
    return response.data.data;
  },
};
