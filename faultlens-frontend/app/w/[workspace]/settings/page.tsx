"use client";

import { WorkspaceGeneralForm } from "@/features/workspaces/components/WorkspaceGeneralForm";
import { useSettingsWorkspace } from "@/features/workspaces/providers/WorkspaceSettingsProvider";

export default function WorkspaceGeneralPage() {
  return <WorkspaceGeneralForm workspace={useSettingsWorkspace()} />;
}
