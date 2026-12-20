import { useQuery } from "@tanstack/react-query";
import { apiClient } from "@/shared/api/client";
import { Endpoints } from "@/shared/api/endpoints";

/** Limits of one workspace type (P11 / 22). */
export interface QuotaLimits {
  dailyLines: number;
  projects: number;
  members: number;
  sources: number;
}

export interface SystemSettingsDto {
  logRetentionDays: number;
  defaultEngine: string;
  language: string;
  aiAvailable: boolean;
  quotas: { personal: QuotaLimits; company: QuotaLimits };
}

export const platformSettingsKey = ["platform", "settings"] as const;

/** Instance-wide settings: the platform administrator reads and changes them (/platform). */
export const usePlatformSettingsQuery = (enabled = true) =>
  useQuery({
    queryKey: platformSettingsKey,
    queryFn: async () =>
      (await apiClient.get<{ data: SystemSettingsDto }>(Endpoints.PLATFORM.SETTINGS)).data.data,
    staleTime: 5 * 60_000,
    enabled,
  });
