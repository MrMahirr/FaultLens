import { useQuery } from "@tanstack/react-query";
import { useUserId } from "@/features/auth/hooks/useUserId";
import { WorkspaceApi } from "./workspaceApi";

export const workspaceKeys = {
  all: ["workspaces"] as const,
  /** Per user: a cache entry left behind by someone else in this tab can never be served. */
  list: (userId: string) => [...workspaceKeys.all, userId] as const,
};

export const useWorkspacesQuery = (options?: { enabled?: boolean }) => {
  const userId = useUserId();
  return useQuery({
    queryKey: workspaceKeys.list(userId ?? ""),
    queryFn: WorkspaceApi.list,
    enabled: (options?.enabled ?? true) && userId !== null,
  });
};
