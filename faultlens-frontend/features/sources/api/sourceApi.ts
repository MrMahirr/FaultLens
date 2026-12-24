import { apiClient } from "@/shared/api/client";
import { Endpoints } from "@/shared/api/endpoints";
import { HttpMethod } from "@/shared/api/methods";
import type { ConnectionTestResponse, LogSourceDto } from "@/features/sources/types/source.types";

export const SourceApi = {
  getSources: async (): Promise<LogSourceDto[]> => {
    const response = await apiClient({
      method: HttpMethod.GET,
      url: Endpoints.SOURCES.LIST,
    });
    return response.data.data;
  },

  testConnection: async (
    id: number,
    override?: Partial<LogSourceDto>,
  ): Promise<ConnectionTestResponse> => {
    const response = await apiClient({
      method: HttpMethod.POST,
      url: Endpoints.SOURCES.TEST(id),
      ...(override ? { data: override } : {}),
    });
    return (response.data.data ?? { connected: false }) as ConnectionTestResponse;
  },

  testConfig: async (data: Partial<LogSourceDto>): Promise<ConnectionTestResponse> => {
    const response = await apiClient({
      method: HttpMethod.POST,
      url: Endpoints.SOURCES.TEST_CONFIG,
      data,
    });
    return (response.data.data ?? { connected: false }) as ConnectionTestResponse;
  },

  createSource: async (data: Partial<LogSourceDto>): Promise<LogSourceDto> => {
    const response = await apiClient({
      method: HttpMethod.POST,
      url: Endpoints.SOURCES.CREATE,
      data,
    });
    return response.data.data;
  },

  updateSource: async (id: number, data: Partial<LogSourceDto>): Promise<LogSourceDto> => {
    const response = await apiClient({
      method: HttpMethod.PUT,
      url: Endpoints.SOURCES.DETAIL(id),
      data,
    });
    return response.data.data;
  },

  setEnabled: async (id: number, enabled: boolean): Promise<LogSourceDto> => {
    const response = await apiClient({
      method: HttpMethod.POST,
      url: enabled ? Endpoints.SOURCES.ENABLE(id) : Endpoints.SOURCES.DISABLE(id),
    });
    return response.data.data;
  },

  deleteSource: async (id: number): Promise<void> => {
    await apiClient({ method: HttpMethod.DELETE, url: Endpoints.SOURCES.DETAIL(id) });
  },
};
