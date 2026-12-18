"use client";

import { ConvertToCompanyCard } from "@/features/members/components/ConvertToCompanyCard";
import { LeaveWorkspaceCard } from "@/features/members/components/LeaveWorkspaceCard";
import { WorkspaceGeneralForm } from "@/features/workspaces/components/WorkspaceGeneralForm";
import { useSettingsWorkspace } from "@/features/workspaces/providers/WorkspaceSettingsProvider";

export default function WorkspaceGeneralPage() {
  const workspace = useSettingsWorkspace();
  return (
    <div className="stack gap-6">
      <WorkspaceGeneralForm workspace={workspace} />
      <ConvertToCompanyCard workspace={workspace} />
      <LeaveWorkspaceCard workspace={workspace} />
    </div>
  );
}
