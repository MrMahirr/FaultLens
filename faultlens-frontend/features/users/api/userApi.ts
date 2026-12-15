import { apiClient } from "@/shared/api/client";
import { Endpoints } from "@/shared/api/endpoints";
import { HttpMethod } from "@/shared/api/methods";
import type { Role } from "@/features/auth/hooks/useCan";
import type { CreateUserInput, ManagedUser } from "../types/user.types";

/** User management REST client (/api/v1/platform/users, platform administrator only). */
export const UserApi = {
  list: async (): Promise<ManagedUser[]> => {
    const response = await apiClient({
      method: HttpMethod.GET,
      url: Endpoints.PLATFORM.USERS.LIST,
    });
    return response.data.data;
  },

  create: async (input: CreateUserInput): Promise<ManagedUser> => {
    const response = await apiClient({
      method: HttpMethod.POST,
      url: Endpoints.PLATFORM.USERS.LIST,
      data: input,
    });
    return response.data.data;
  },

  changeRole: async (id: number, role: Role): Promise<ManagedUser> => {
    const response = await apiClient({
      method: HttpMethod.PUT,
      url: Endpoints.PLATFORM.USERS.ROLE(id),
      data: { role },
    });
    return response.data.data;
  },

  resetPassword: async (id: number, password: string): Promise<ManagedUser> => {
    const response = await apiClient({
      method: HttpMethod.POST,
      url: Endpoints.PLATFORM.USERS.RESET_PASSWORD(id),
      data: { password },
    });
    return response.data.data;
  },

  remove: async (id: number): Promise<void> => {
    await apiClient({ method: HttpMethod.DELETE, url: Endpoints.PLATFORM.USERS.DETAIL(id) });
  },
};
