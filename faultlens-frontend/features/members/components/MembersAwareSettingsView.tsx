"use client";

import type { ReactNode } from "react";
import { WorkspaceSettingsView } from "@/features/workspaces/components/WorkspaceSettingsView";
import { canManageWorkspace } from "@/features/workspaces/lib/roles";
import { useSettingsWorkspace } from "@/features/workspaces/providers/WorkspaceSettingsProvider";
import { useInvitationsQuery, useMembersQuery } from "../api/useMembers";

/**
 * The settings frame with the counts of members and invitations on their tabs. They share the cache
 * of the pages themselves; a plain member does not see those tabs and never asks for the numbers.
 */
export function MembersAwareSettingsView({ children }: { children: ReactNode }) {
  const workspace = useSettingsWorkspace();
  const manage = canManageWorkspace(workspace.role);
  const members = useMembersQuery(workspace.id, { enabled: manage });
  const invitations = useInvitationsQuery(workspace.id, { enabled: manage });
  return (
    <WorkspaceSettingsView
      counts={{ members: members.data?.length, invitations: invitations.data?.length }}
    >
      {children}
    </WorkspaceSettingsView>
  );
}
