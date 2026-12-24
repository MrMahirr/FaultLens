"use client";

import { use, type ReactNode } from "react";
import { AppShell, AuthGuard } from "@/shared/components/layout/AppShell";
import { WorkspaceSettingsProvider } from "@/features/workspaces/providers/WorkspaceSettingsProvider";
import { MembersAwareSettingsView } from "@/features/members/components/MembersAwareSettingsView";
import { safeDecodeURIComponent } from "@/features/workspaces/hooks/projectPath";

/** Workspace settings: no project, so no ProjectProvider; the workspace comes from the address. */
export function WorkspaceSettingsShell({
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
          <MembersAwareSettingsView>{children}</MembersAwareSettingsView>
        </WorkspaceSettingsProvider>
      </AppShell>
    </AuthGuard>
  );
}
