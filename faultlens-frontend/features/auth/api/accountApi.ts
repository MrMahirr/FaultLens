import { apiClient } from "@/shared/api/client";
import { Endpoints } from "@/shared/api/endpoints";
import { HttpMethod } from "@/shared/api/methods";

export interface LinkedIdentity {
  provider: string;
  email: string | null;
  createdAt: string;
}

export interface AccountIdentitiesResponse {
  identities: LinkedIdentity[];
  hasPassword: boolean;
}

export interface LinkGoogleRequest {
  password: string;
}

export interface LinkGoogleResponse {
  authorizeUrl: string;
}

export interface DeleteAccountRequest {
  password?: string;
}

export type DeleteAccountOutcome = "deleted" | "confirmation_sent";

export interface ConfirmDeleteAccountRequest {
  token: string;
}

export const AccountApi = {
  listIdentities: async (): Promise<AccountIdentitiesResponse> => {
    const response = await apiClient({
      method: HttpMethod.GET,
      url: Endpoints.ACCOUNT.IDENTITIES,
    });
    return response.data.data;
  },

  /**
   * Verifies current password and binds the single-use `fl_oauth_link` HttpOnly cookie to this
   * browser. Must always include `withCredentials: true` so the browser stores the cookie before
   * navigating to `authorizeUrl`.
   */
  startGoogleLink: async (data: LinkGoogleRequest): Promise<LinkGoogleResponse> => {
    const response = await apiClient({
      method: HttpMethod.POST,
      url: Endpoints.ACCOUNT.IDENTITY_GOOGLE,
      data,
      withCredentials: true,
    });
    return response.data.data;
  },

  unlinkGoogle: async (): Promise<void> => {
    await apiClient({
      method: HttpMethod.DELETE,
      url: Endpoints.ACCOUNT.IDENTITY_GOOGLE,
    });
  },

  /**
   * Deletes the account immediately (HTTP 204, password-verified) or requests an e-mail
   * confirmation link (HTTP 202, passwordless accounts).
   */
  deleteAccount: async (data: DeleteAccountRequest = {}): Promise<DeleteAccountOutcome> => {
    const response = await apiClient({
      method: HttpMethod.POST,
      url: Endpoints.ACCOUNT.DELETE,
      data,
      withCredentials: true,
    });
    return response.status === 202 ? "confirmation_sent" : "deleted";
  },

  confirmAccountDeletion: async (data: ConfirmDeleteAccountRequest): Promise<void> => {
    await apiClient({
      method: HttpMethod.POST,
      url: Endpoints.ACCOUNT.DELETE_CONFIRM,
      data,
      withCredentials: true,
    });
  },
};
