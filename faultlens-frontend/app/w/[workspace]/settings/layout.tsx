"use client";

import { use, type ReactNode } from "react";
import { AuthGuard, AppShell } from "@/shared/components/layout/AppShell";
import { WorkspaceSettingsProvider } from "@/features/workspaces/providers/WorkspaceSettingsProvider";
import { WorkspaceSettingsView } from "@/features/workspaces/components/WorkspaceSettingsView";
import { safeDecodeURIComponent } from "@/features/workspaces/hooks/projectPath";

/** Workspace settings: no project, so no ProjectProvider; the workspace comes from the address. */
export default function WorkspaceSettingsLayout({
  params,
  children,
}: {
  params: Promise<{ workspace: string }>;
  children: ReactNode;
}) {
  const { workspace } = use(params);

  return (
    <AuthGuard>
      <AppShell>
        <WorkspaceSettingsProvider workspaceSlug={safeDecodeURIComponent(workspace)}>
          <WorkspaceSettingsView>{children}</WorkspaceSettingsView>
        </WorkspaceSettingsProvider>
      </AppShell>
    </AuthGuard>
  );
}
