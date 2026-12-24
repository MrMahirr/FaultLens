"use client";

import { ProjectsPanel } from "@/features/workspaces/components/ProjectsPanel";
import { useSettingsWorkspace } from "@/features/workspaces/providers/WorkspaceSettingsProvider";

export default function WorkspaceProjectsPage() {
  return <ProjectsPanel workspace={useSettingsWorkspace()} />;
}
