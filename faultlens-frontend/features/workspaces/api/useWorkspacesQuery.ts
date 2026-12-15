import { useMemo } from "react";
import { useQuery } from "@tanstack/react-query";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { decodeJwt } from "@/shared/lib/jwt";
import { WorkspaceApi } from "./workspaceApi";

export const workspaceKeys = {
  all: ["workspaces"] as const,
  /** Per user: a cache entry left behind by someone else in this tab can never be served. */
  list: (userId: string) => [...workspaceKeys.all, userId] as const,
};

/** Id of the signed-in user (the access token's subject); null while no token is held. */
function useUserId(): string | null {
  const token = useAuthStore((state) => state.token);
  return useMemo(() => (token ? (decodeJwt(token)?.sub ?? null) : null), [token]);
}

export const useWorkspacesQuery = (options?: { enabled?: boolean }) => {
  const userId = useUserId();
  return useQuery({
    queryKey: workspaceKeys.list(userId ?? ""),
    queryFn: WorkspaceApi.list,
    enabled: (options?.enabled ?? true) && userId !== null,
  });
};
