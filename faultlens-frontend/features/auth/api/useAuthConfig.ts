import { useQuery } from "@tanstack/react-query";
import { AuthApi, type AuthConfigResponse } from "./authApi";

export const AUTH_CONFIG_QUERY_KEY = ["auth", "config"] as const;

/** Public capabilities and read-only config (registration, Google, reset, workspace restore window) from GET /auth/config. */
export function useAuthConfig() {
  return useQuery<AuthConfigResponse>({
    queryKey: AUTH_CONFIG_QUERY_KEY,
    queryFn: AuthApi.getConfig,
    staleTime: 5 * 60_000,
    retry: false,
  });
}
