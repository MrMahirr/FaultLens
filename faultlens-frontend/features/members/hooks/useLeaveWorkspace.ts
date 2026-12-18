"use client";

import { useMutation } from "@tanstack/react-query";
import { useRouter } from "next/navigation";
import { useUserId } from "@/features/auth/hooks/useUserId";
import { workspaceKeys } from "@/features/workspaces/api/useWorkspacesQuery";
import { clearLastUsedProject, getLastUsedProject } from "@/features/workspaces/hooks/lastProject";
import { useWorkspaceQueryClient } from "@/features/workspaces/providers/ProjectProvider";
import type { Workspace } from "@/features/workspaces/types/workspace.types";
import { forgetWorkspaceData } from "../api/useMembers";
import { MemberApi } from "../api/memberApi";
import { destinationAfterLeaving } from "../lib/leave";

/**
 * Leaves a workspace (one's own id on the member delete). Afterwards the app opens another
 * workspace, and nothing the client held of the left one stays: its members and invitations, the
 * remembered project, the workspace list entry.
 */
export function useLeaveWorkspace() {
  const client = useWorkspaceQueryClient();
  const router = useRouter();
  const userId = useUserId();

  return useMutation(
    {
      // Not repeated: a second "leave" after the first worked finds no workspace to leave.
      retry: false,
      mutationFn: (workspace: Workspace) => {
        if (userId === null) return Promise.reject(new Error("Not signed in"));
        return MemberApi.remove(workspace.id, Number(userId));
      },
      onSuccess: async (_result, workspace) => {
        const known = client.getQueryData<Workspace[]>(workspaceKeys.list(userId ?? "")) ?? [];
        // Navigate first: with the list already refreshed, this page would turn into "not found".
        router.replace(destinationAfterLeaving(known, workspace.id));
        if (getLastUsedProject()?.workspaceSlug === workspace.slug) clearLastUsedProject();
        forgetWorkspaceData(client, userId, workspace.id);
        await client.invalidateQueries({ queryKey: workspaceKeys.all });
      },
    },
    client,
  );
}
