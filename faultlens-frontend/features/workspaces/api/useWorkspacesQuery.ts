import { useQuery } from "@tanstack/react-query";
import { useUserId } from "@/features/auth/hooks/useUserId";
import { WorkspaceApi } from "./workspaceApi";

export const workspaceKeys = {
  all: ["workspaces"] as const,
  /** Per user: a cache entry left behind by someone else in this tab can never be served. */
  list: (userId: string) => [...workspaceKeys.all, userId] as const,
  /** Soft-deleted workspaces the caller owned that can still be restored (P11 / 23). */
  deleted: (userId: string) => [...workspaceKeys.all, userId, "deleted"] as const,
  /** Under the list's key: whatever refreshes the workspaces refreshes the usage too. */
  usage: (userId: string, workspaceId: number) =>
    [...workspaceKeys.all, userId, "usage", workspaceId] as const,
};

export const useWorkspacesQuery = (options?: { enabled?: boolean }) => {
  const userId = useUserId();
  return useQuery({
    queryKey: workspaceKeys.list(userId ?? ""),
    queryFn: WorkspaceApi.list,
    enabled: (options?.enabled ?? true) && userId !== null,
  });
};

export const useDeletedWorkspacesQuery = (options?: { enabled?: boolean }) => {
  const userId = useUserId();
  return useQuery({
    queryKey: workspaceKeys.deleted(userId ?? ""),
    queryFn: WorkspaceApi.listDeleted,
    enabled: (options?.enabled ?? true) && userId !== null,
  });
};
