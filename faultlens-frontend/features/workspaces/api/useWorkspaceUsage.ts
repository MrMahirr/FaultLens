import { useQuery } from "@tanstack/react-query";
import { useUserId } from "@/features/auth/hooks/useUserId";
import { WorkspaceApi } from "./workspaceApi";
import { workspaceKeys } from "./useWorkspacesQuery";

/** About a minute: the daily lines move while logs arrive. TanStack pauses it in a hidden tab. */
export const USAGE_REFETCH_MS = 60_000;

/** Usage of a workspace's limits; the API answers owners and admins only. */
export const useWorkspaceUsage = (workspaceId: number, enabled = true) => {
  const userId = useUserId();
  return useQuery({
    queryKey: workspaceKeys.usage(userId ?? "", workspaceId),
    queryFn: () => WorkspaceApi.usage(workspaceId),
    enabled: enabled && userId !== null,
    refetchInterval: USAGE_REFETCH_MS,
    // Sources and the platform limits change in other query clients: read again whenever the card opens.
    staleTime: 0,
  });
};
