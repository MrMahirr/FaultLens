"use client";

import { use } from "react";
import { AppShell, AuthGuard } from "@/shared/components/layout/AppShell";
import { WorkspaceSettingsProvider } from "@/features/workspaces/providers/WorkspaceSettingsProvider";
import { WorkspaceHome } from "@/features/workspaces/components/WorkspaceHome";
import { safeDecodeURIComponent } from "@/features/workspaces/hooks/projectPath";

/** A workspace's own address: its project, or the way forward when there is none yet. */
export function WorkspaceHomeShell({ params }: { params: Promise<{ workspace: string }> }) {
  const { workspace } = use(params);

  return (
    <AuthGuard>
      <AppShell>
        <WorkspaceSettingsProvider workspaceSlug={safeDecodeURIComponent(workspace)}>
          <WorkspaceHome />
        </WorkspaceSettingsProvider>
      </AppShell>
    </AuthGuard>
  );
}
