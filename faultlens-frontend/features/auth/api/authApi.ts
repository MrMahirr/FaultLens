import { apiClient } from "@/shared/api/client";
import { Endpoints } from "@/shared/api/endpoints";
import { HttpMethod } from "@/shared/api/methods";
import type { WorkspaceType } from "@/features/workspaces/types/workspace.types";

export interface LoginRequest {
  username: string;
  password: string;
}

export interface LoginResponse {
  token: string;
  expiresAt: string;
  /** True when the user must choose a new password before using the app. */
  mustChangePassword: boolean;
}

export interface ChangePasswordRequest {
  currentPassword: string;
  newPassword: string;
}

export interface AuthConfigResponse {
  registrationEnabled: boolean;
  googleEnabled: boolean;
}

export interface RegisterRequest {
  username: string;
  email: string;
  password: string;
  accountType: WorkspaceType;
  workspaceName?: string;
  locale?: string;
}

export interface RegistrationAcceptedResponse {
  status: string;
}

export interface VerifyEmailRequest {
  token: string;
  /** The password chosen at registration; proves the verifier is the person who registered. */
  password: string;
}

export interface ResendVerificationRequest {
  email: string;
}

export const AuthApi = {
  getConfig: async (): Promise<AuthConfigResponse> => {
    const response = await apiClient({
      method: HttpMethod.GET,
      url: Endpoints.AUTH.CONFIG,
    });
    return response.data.data;
  },

  register: async (data: RegisterRequest): Promise<RegistrationAcceptedResponse> => {
    const response = await apiClient({
      method: HttpMethod.POST,
      url: Endpoints.AUTH.REGISTER,
      data,
    });
    return response.data.data;
  },

  verifyEmail: async (data: VerifyEmailRequest): Promise<LoginResponse> => {
    const response = await apiClient({
      method: HttpMethod.POST,
      url: Endpoints.AUTH.VERIFY_EMAIL,
      data,
    });
    return response.data.data;
  },

  resendVerification: async (
    data: ResendVerificationRequest,
  ): Promise<RegistrationAcceptedResponse> => {
    const response = await apiClient({
      method: HttpMethod.POST,
      url: Endpoints.AUTH.RESEND_VERIFICATION,
      data,
    });
    return response.data.data;
  },

  login: async (data: LoginRequest): Promise<LoginResponse> => {
    const response = await apiClient({
      method: HttpMethod.POST,
      url: Endpoints.AUTH.LOGIN,
      data,
    });
    return response.data.data;
  },

  /** Changes the password; the response carries a fresh, unrestricted token. */
  changePassword: async (data: ChangePasswordRequest): Promise<LoginResponse> => {
    const response = await apiClient({
      method: HttpMethod.PUT,
      url: Endpoints.AUTH.CHANGE_PASSWORD,
      data,
    });
    return response.data.data;
  },
};
