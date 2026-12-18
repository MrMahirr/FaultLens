"use client";

import { ManagersOnly } from "@/features/members/components/ManagersOnly";
import { MembersPanel } from "@/features/members/components/MembersPanel";
import { useSettingsWorkspace } from "@/features/workspaces/providers/WorkspaceSettingsProvider";

export default function WorkspaceMembersPage() {
  const workspace = useSettingsWorkspace();
  return (
    <ManagersOnly workspace={workspace}>
      <MembersPanel workspace={workspace} />
    </ManagersOnly>
  );
}
