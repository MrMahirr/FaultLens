"use client";

import { ManagersOnly } from "@/features/members/components/ManagersOnly";
import { PendingInvitations } from "@/features/members/components/PendingInvitations";
import { useSettingsWorkspace } from "@/features/workspaces/providers/WorkspaceSettingsProvider";

export default function WorkspaceInvitationsPage() {
  const workspace = useSettingsWorkspace();
  return (
    <ManagersOnly workspace={workspace}>
      <PendingInvitations workspace={workspace} />
    </ManagersOnly>
  );
}
