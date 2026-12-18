import { apiClient } from "@/shared/api/client";
import { Endpoints } from "@/shared/api/endpoints";
import { HttpMethod } from "@/shared/api/methods";
import type { ApiResponse } from "@/shared/types/api.types";
import type { Workspace } from "@/features/workspaces/types/workspace.types";
import type {
  CreateStaffInput,
  ResetMemberPasswordInput,
  TransferOwnershipInput,
  UpdateMemberInput,
  WorkspaceMember,
} from "../types/member.types";

/**
 * Members and staff accounts of a workspace. Owners and admins list, create, change, remove and
 * reset; only an owner converts or hands the workspace over. The API decides every time.
 */
export const MemberApi = {
  list: async (workspaceId: number): Promise<WorkspaceMember[]> => {
    const response = await apiClient<ApiResponse<WorkspaceMember[]>>({
      method: HttpMethod.GET,
      url: Endpoints.WORKSPACES.MEMBERS(workspaceId),
    });
    return response.data.data;
  },

  createStaff: async (workspaceId: number, input: CreateStaffInput): Promise<WorkspaceMember> => {
    const response = await apiClient<ApiResponse<WorkspaceMember>>({
      method: HttpMethod.POST,
      url: Endpoints.WORKSPACES.STAFF(workspaceId),
      data: input,
    });
    return response.data.data;
  },

  update: async (
    workspaceId: number,
    userId: number,
    input: UpdateMemberInput,
  ): Promise<WorkspaceMember> => {
    const response = await apiClient<ApiResponse<WorkspaceMember>>({
      method: HttpMethod.PATCH,
      url: Endpoints.WORKSPACES.MEMBER(workspaceId, userId),
      data: input,
    });
    return response.data.data;
  },

  /** Removes a member; one's own id leaves the workspace. A staff account is closed. */
  remove: async (workspaceId: number, userId: number): Promise<void> => {
    await apiClient({
      method: HttpMethod.DELETE,
      url: Endpoints.WORKSPACES.MEMBER(workspaceId, userId),
    });
  },

  resetPassword: async (
    workspaceId: number,
    userId: number,
    input: ResetMemberPasswordInput,
  ): Promise<void> => {
    await apiClient({
      method: HttpMethod.POST,
      url: Endpoints.WORKSPACES.MEMBER_RESET_PASSWORD(workspaceId, userId),
      data: input,
    });
  },

  transferOwnership: async (workspaceId: number, input: TransferOwnershipInput): Promise<void> => {
    await apiClient({
      method: HttpMethod.POST,
      url: Endpoints.WORKSPACES.TRANSFER_OWNERSHIP(workspaceId),
      data: input,
    });
  },

  /** Personal to company, once and for all. */
  convertToCompany: async (workspaceId: number): Promise<Workspace> => {
    const response = await apiClient<ApiResponse<Workspace>>({
      method: HttpMethod.POST,
      url: Endpoints.WORKSPACES.CONVERT_TO_COMPANY(workspaceId),
    });
    return response.data.data;
  },
};
