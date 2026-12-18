"use client";

import { use } from "react";
import { AuthGuard, AppShell } from "@/shared/components/layout/AppShell";
import { WorkspaceSettingsProvider } from "@/features/workspaces/providers/WorkspaceSettingsProvider";
import { WorkspaceHome } from "@/features/workspaces/components/WorkspaceHome";
import { safeDecodeURIComponent } from "@/features/workspaces/hooks/projectPath";

/** A workspace's own address: its project, or the way forward when there is none yet. */
export default function WorkspaceHomePage({ params }: { params: Promise<{ workspace: string }> }) {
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
