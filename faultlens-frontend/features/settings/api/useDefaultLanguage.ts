import { useQuery } from "@tanstack/react-query";
import { apiClient } from "@/shared/api/client";
import { Endpoints } from "@/shared/api/endpoints";

export interface DefaultLanguageDto {
  language: string;
}

export const defaultLanguageKey = ["settings", "language"] as const;

/** The instance default language: any signed-in user may read it (the rest is platform-only). */
export const useDefaultLanguageQuery = (enabled = true) =>
  useQuery({
    queryKey: defaultLanguageKey,
    queryFn: async () =>
      (await apiClient.get<{ data: DefaultLanguageDto }>(Endpoints.SETTINGS.LANGUAGE)).data.data,
    staleTime: 5 * 60_000,
    enabled,
  });
