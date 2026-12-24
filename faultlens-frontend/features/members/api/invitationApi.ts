import { apiClient } from "@/shared/api/client";
import { Endpoints } from "@/shared/api/endpoints";
import { HttpMethod } from "@/shared/api/methods";
import type { ApiResponse } from "@/shared/types/api.types";
import type { LoginResponse } from "@/features/auth/api/authApi";
import type { Workspace } from "@/features/workspaces/types/workspace.types";
import type {
  CreateInvitationInput,
  Invitation,
  InvitationPreview,
  RegisterInvitedInput,
} from "../types/member.types";

/** The invitations of a workspace, for its owners and admins. */
export const InvitationApi = {
  list: async (workspaceId: number): Promise<Invitation[]> => {
    const response = await apiClient<ApiResponse<Invitation[]>>({
      method: HttpMethod.GET,
      url: Endpoints.WORKSPACES.INVITATIONS(workspaceId),
    });
    return response.data.data;
  },

  create: async (workspaceId: number, input: CreateInvitationInput): Promise<Invitation> => {
    const response = await apiClient<ApiResponse<Invitation>>({
      method: HttpMethod.POST,
      url: Endpoints.WORKSPACES.INVITATIONS(workspaceId),
      data: input,
    });
    return response.data.data;
  },

  revoke: async (workspaceId: number, invitationId: number): Promise<void> => {
    await apiClient({
      method: HttpMethod.DELETE,
      url: Endpoints.WORKSPACES.INVITATION(workspaceId, invitationId),
    });
  },

  /** Mails the invitation again with a new link; the earlier one stops working. */
  resend: async (workspaceId: number, invitationId: number): Promise<Invitation> => {
    const response = await apiClient<ApiResponse<Invitation>>({
      method: HttpMethod.POST,
      url: Endpoints.WORKSPACES.INVITATION_RESEND(workspaceId, invitationId),
    });
    return response.data.data;
  },
};

/**
 * Using an invitation link. The token goes in the body only, never in a path, query or cache key.
 * Preview and register are public and are sent without an Authorization header: a session that
 * must still change its password would be refused (403) on a call that needs no session at all.
 */
export const InvitationLinkApi = {
  preview: async (token: string): Promise<InvitationPreview> => {
    const response = await apiClient<ApiResponse<InvitationPreview>>({
      method: HttpMethod.POST,
      url: Endpoints.INVITATIONS.PREVIEW,
      data: { token },
      skipAuth: true,
    });
    return response.data.data;
  },

  /** The signed-in account joins; the API answers with the workspace as the new member sees it. */
  accept: async (token: string, onSessionExpired?: () => void): Promise<Workspace> => {
    const response = await apiClient<ApiResponse<Workspace>>({
      method: HttpMethod.POST,
      url: Endpoints.INVITATIONS.ACCEPT,
      data: { token },
      onSessionExpired,
    });
    return response.data.data;
  },

  /** Makes the account of the invited address, joins it and signs it in. */
  register: async (input: RegisterInvitedInput): Promise<LoginResponse> => {
    const response = await apiClient<ApiResponse<LoginResponse>>({
      method: HttpMethod.POST,
      url: Endpoints.INVITATIONS.REGISTER,
      data: input,
      skipAuth: true,
    });
    return response.data.data;
  },

  /**
   * The workspaces of the account that was just registered, asked with its own token before the
   * session is stored: the screen then switches once, to the result, and not in between.
   */
  workspacesOf: async (token: string): Promise<Workspace[]> => {
    const response = await apiClient<ApiResponse<Workspace[]>>({
      method: HttpMethod.GET,
      url: Endpoints.WORKSPACES.LIST,
      headers: { Authorization: `Bearer ${token}` },
      // The interceptor must not swap in another account's token for the one given here.
      skipAuth: true,
    });
    return response.data.data;
  },
};
